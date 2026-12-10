package com.enterprise.aiassistant.backend.eval.component;

import com.enterprise.aiassistant.backend.ai.analytics.usage.enums.ConversationType;
import com.enterprise.aiassistant.backend.ai.analytics.usage.listener.AIUsageContext;
import com.enterprise.aiassistant.backend.ai.chat.conversation.entity.AIConversation;
import com.enterprise.aiassistant.backend.ai.chat.intent.enums.Intent;
import com.enterprise.aiassistant.backend.ai.knowledge.generation.dto.GenerationContext;
import com.enterprise.aiassistant.backend.ai.knowledge.generation.dto.ReportGenerationInput;
import com.enterprise.aiassistant.backend.ai.knowledge.generation.dto.SummaryGenerationInput;
import com.enterprise.aiassistant.backend.ai.knowledge.generation.enums.GeneratedType;
import com.enterprise.aiassistant.backend.ai.knowledge.qa.config.DocumentQAConfig;
import com.enterprise.aiassistant.backend.eval.support.CaseCapture;
import com.enterprise.aiassistant.backend.eval.support.Corpus;
import com.enterprise.aiassistant.backend.eval.support.EvalIo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.service.Result;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Thân (body) của từng test case cho các thành phần AI. Mỗi hàm gọi đúng bean thật của ứng dụng
// theo cùng thứ tự/tham số với luồng chạy thật, chỉ bỏ phần lưu DB.
public final class AiComponents {

    // Id hội thoại giả (dương, không đụng DB) cho các bean cần conversation.getId().
    private static final long EVAL_CONVERSATION_ID_BASE = 9_000_000L;

    private AiComponents() {
    }

    private static Map<String, Object> failedIf(CaseCapture capture, Map<String, Object> out, String what) {
        // IntentClassifier / QuestionRewriter tự fallback khi gọi Gemini lỗi (không ném exception),
        // nên phát hiện qua bản ghi usage FAILED để không tính nhầm kết quả fallback là dự đoán thật.
        if (capture.hasFailedCall()) {
            String error = capture.firstFailedCallError();
            out.put("status", com.enterprise.aiassistant.backend.eval.support.ErrorClassifier.classify(error));
            out.put("error", what + " fell back after a failed Gemini call: " + error);
        }
        return out;
    }

    // ---------- Intent classification ----------
    public static Map<String, Object> intent(EvalContext ctx, ObjectNode c, CaseCapture capture) {
        String message = c.path("message").asText();
        Intent predicted;
        try (AIUsageContext ignored = AIUsageContext.open(ConversationType.DOCUMENT_QA, null, null)) {
            predicted = capture.step("intent", "intent", () -> ctx.intentClassifier().classify(message));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("message", message);
        out.put("expected_intent", c.path("expected_intent").asText());
        out.put("predicted_intent", predicted.name());
        return failedIf(capture, out, "Intent classification");
    }

    // ---------- Question rewriting (+ retrieval trước/sau khi viết lại) ----------
    public static Map<String, Object> rewrite(EvalContext ctx, ObjectNode c, CaseCapture capture, long index) {
        long conversationId = EVAL_CONVERSATION_ID_BASE + index;
        List<String[]> turns = new ArrayList<>();
        for (JsonNode turn : c.path("history")) {
            turns.add(new String[]{turn.path("user").asText(), turn.path("assistant").asText()});
        }
        String memory = ctx.memoryService().prepare(conversationId, turns);
        AIConversation conversation = AIConversation.builder()
                .id(conversationId)
                .conversationType(ConversationType.DOCUMENT_QA)
                .build();
        String question = c.path("question").asText();
        List<Long> versionIds = ctx.versionIdsOf(c.path("attached_docs"));
        Map<String, Object> out = new LinkedHashMap<>();
        try (AIUsageContext ignored = AIUsageContext.open(ConversationType.DOCUMENT_QA, conversationId, null)) {
            String rewritten = capture.step("rewrite", "rewrite", () -> ctx.questionRewriter().rewrite(conversation, question));
            out.put("question", question);
            out.put("memory_context", memory);
            out.put("rewritten_question", rewritten);
            out.put("changed", !rewritten.equals(question));
            failedIf(capture, out, "Question rewriting");
            int depth = ctx.settings().retrievalDepth();
            out.put("retrieval_original", capture.step("retrieve_original", "none",
                    () -> ctx.retrieve(question, versionIds, depth)));
            out.put("retrieval_rewritten", capture.step("retrieve_rewritten", "none",
                    () -> ctx.retrieve(rewritten, versionIds, depth)));
        } finally {
            ctx.memoryService().clear(conversationId);
        }
        out.put("retrieval_depth", ctx.settings().retrievalDepth());
        return out;
    }

    // ---------- Retrieval (xếp hạng đầy đủ, không ngưỡng) ----------
    public static Map<String, Object> retrieval(EvalContext ctx, ObjectNode c, CaseCapture capture) {
        String question = c.path("question").asText();
        List<Long> versionIds = ctx.versionIdsOf(c.path("attached_docs"));
        Map<String, Object> out = new LinkedHashMap<>();
        try (AIUsageContext ignored = AIUsageContext.open(ConversationType.DOCUMENT_QA, null, null)) {
            out.put("question", question);
            out.put("hits", capture.step("retrieve", "none",
                    () -> ctx.retrieve(question, versionIds, ctx.settings().retrievalDepth())));
        }
        out.put("retrieval_depth", ctx.settings().retrievalDepth());
        return out;
    }

    // ---------- Document QA (RAG đầy đủ qua DocumentQAAssistant) ----------
    public static Map<String, Object> documentQa(EvalContext ctx, ObjectNode c, CaseCapture capture, long index) {
        String question = c.path("question").asText();
        List<Long> versionIds = ctx.versionIdsOf(c.path("attached_docs"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("question", question);
        try (AIUsageContext ignored = AIUsageContext.open(ConversationType.DOCUMENT_QA, null, null)) {
            String query = question;
            if (ctx.settings().qaRewrite()) {
                // Hội thoại 1 lượt: memory rỗng, giống lượt hỏi đầu tiên trong ứng dụng.
                long conversationId = EVAL_CONVERSATION_ID_BASE + 500_000 + index;
                AIConversation conversation = AIConversation.builder().id(conversationId)
                        .conversationType(ConversationType.DOCUMENT_QA).build();
                query = capture.step("rewrite", "rewrite", () -> ctx.questionRewriter().rewrite(conversation, question));
            }
            out.put("query_used", query);
            out.putAll(answer(ctx, capture, query, ctx.memoryHelper().emptyContext(), versionIds));
        }
        return out;
    }

    // Giống DocumentQAServiceImpl.answer: cùng InvocationParameters, cùng memory, gọi qua LLMHelper.
    static Map<String, Object> answer(EvalContext ctx, CaseCapture capture, String query, String memory,
                                      List<Long> versionIds) {
        InvocationParameters parameters = InvocationParameters.from(Map.of(
                DocumentQAConfig.QUESTION, query,
                DocumentQAConfig.DOCUMENT_VERSION_IDS, versionIds));
        Result<String> result = capture.step("qa", "generation",
                () -> ctx.llmHelper().call(() -> ctx.documentQAAssistant().answer(query, memory, parameters)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("answer", result.content());
        List<Map<String, Object>> contexts = new ArrayList<>();
        List<Content> sources = result.sources() == null ? List.of() : result.sources();
        for (int i = 0; i < sources.size(); i++) {
            contexts.add(ctx.hit(sources.get(i), i + 1));
        }
        out.put("contexts", contexts);
        out.put("finish_reason", result.finishReason() == null ? null : result.finishReason().name());
        out.put("top_k", ctx.effectiveTopK());
        out.put("score_threshold", ctx.effectiveThreshold());
        return out;
    }

    // ---------- Content generation ----------
    public static Map<String, Object> generation(EvalContext ctx, ObjectNode c, CaseCapture capture) throws Exception {
        String type = c.path("type").asText();
        JsonNode input = c.path("input");
        ConversationType conversationType = switch (type) {
            case "EMAIL" -> ConversationType.EMAIL_GENERATION;
            case "REPORT" -> ConversationType.REPORT_GENERATION;
            case "SUMMARY" -> ConversationType.SUMMARY_GENERATION;
            case "FORM" -> ConversationType.FORM_GENERATION;
            default -> throw new IllegalArgumentException("Unknown generation type " + type);
        };
        AIConversation conversation = AIConversation.builder().id(EVAL_CONVERSATION_ID_BASE)
                .conversationType(conversationType).build();
        GenerationContext context = switch (type) {
            case "EMAIL" -> ctx.emailHandler().handle(input, conversation);
            case "FORM" -> ctx.formHandler().handle(input, conversation);
            case "REPORT" -> reportContext(ctx, input, c.path("source_docs"));
            default -> summaryContext(ctx, input, c.path("source_docs"));
        };
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", type);
        out.put("title", context.getTitle());
        out.put("prompt_chars", context.getPrompt().length());
        out.put("prompt_sha256", EvalIo.sha256(context.getPrompt().getBytes(StandardCharsets.UTF_8)));
        // Cùng lời gọi với GenerationServiceImpl: prompt đã điền sẵn gửi thẳng ChatModel qua LLMHelper.
        ChatResponse response;
        try (AIUsageContext ignored = AIUsageContext.open(conversationType, null, null)) {
            response = capture.step("generation", "generation",
                    () -> ctx.llmHelper().call(() -> ctx.chatModel().chat(UserMessage.from(context.getPrompt()))));
        }
        out.put("output", response.aiMessage().text());
        out.put("finish_reason", response.finishReason() == null ? null : response.finishReason().name());
        return out;
    }

    // ReportGenerationHandler/SummaryGenerationHandler lấy văn bản tài liệu từ DB qua DocumentContextService;
    // ở đây dựng chuỗi cùng định dạng ("Document: <title> (v1)\n<toàn văn>\n\n") từ văn bản trích xuất bằng
    // chính TextExtractionService, rồi dùng đúng PromptBuilderService và GenerationHelper của ứng dụng.
    private static String documentContext(EvalContext ctx, JsonNode sourceDocs) {
        StringBuilder context = new StringBuilder();
        for (JsonNode docId : sourceDocs) {
            Corpus.Doc doc = ctx.corpus().require(docId.asText());
            context.append("Document: ").append(doc.title()).append(" (v1)\n");
            context.append(ctx.corpus().extract(doc, ctx.extractionService()).getContent());
            context.append("\n\n");
        }
        return context.toString();
    }

    private static GenerationContext reportContext(EvalContext ctx, JsonNode inputData, JsonNode sourceDocs) {
        ReportGenerationInput input = ctx.generationHelper().parseInput(inputData, ReportGenerationInput.class);
        if (input.getTitle() == null || input.getTitle().isBlank()) {
            throw new IllegalArgumentException("REPORT case requires input.title (same rule as ReportGenerationHandler)");
        }
        String documentContext = documentContext(ctx, sourceDocs);
        ctx.generationHelper().validateSourceDocumentsRequired(documentContext);
        return GenerationContext.builder()
                .prompt(ctx.promptBuilderService().buildReportPrompt(input, documentContext))
                .title(ctx.generationHelper().truncateTitle(input.getTitle(), 120))
                .generatedType(GeneratedType.REPORT)
                .build();
    }

    private static GenerationContext summaryContext(EvalContext ctx, JsonNode inputData, JsonNode sourceDocs) {
        SummaryGenerationInput input = ctx.generationHelper().parseInput(inputData, SummaryGenerationInput.class);
        if (input.getStyle() == null || input.getStyle().isBlank()) {
            throw new IllegalArgumentException("SUMMARY case requires input.style (same rule as SummaryGenerationHandler)");
        }
        String documentContext = documentContext(ctx, sourceDocs);
        ctx.generationHelper().validateSourceDocumentsRequired(documentContext);
        return GenerationContext.builder()
                .prompt(ctx.promptBuilderService().buildSummaryPrompt(input, documentContext))
                .title(ctx.generationHelper().truncateTitle("Summary - " + input.getStyle(), 120))
                .generatedType(GeneratedType.SUMMARY)
                .build();
    }

    // ---------- Pipeline end-to-end (đo độ trễ từng stage của luồng chat DOCUMENT_QA) ----------
    // Theo thứ tự của AIMessageServiceImpl: phân loại intent -> (nếu DOCUMENT_QA) viết lại câu hỏi ->
    // RAG Document QA. Intent khác thì chỉ ghi lại hướng định tuyến (không chạy handler khác).
    public static Map<String, Object> pipeline(EvalContext ctx, ObjectNode c, CaseCapture capture, long index) {
        String question = c.path("question").asText();
        List<Long> versionIds = ctx.versionIdsOf(c.path("attached_docs"));
        long conversationId = EVAL_CONVERSATION_ID_BASE + 700_000 + index;
        AIConversation conversation = AIConversation.builder().id(conversationId)
                .conversationType(ConversationType.DOCUMENT_QA).build();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("question", question);
        try (AIUsageContext ignored = AIUsageContext.open(ConversationType.DOCUMENT_QA, conversationId, null)) {
            Intent intent = capture.step("intent", "intent", () -> ctx.intentClassifier().classify(question));
            out.put("predicted_intent", intent.name());
            if (intent != Intent.DOCUMENT_QA) {
                out.put("routed_to", intent.name());
                return failedIf(capture, out, "Pipeline");
            }
            out.put("routed_to", "DOCUMENT_QA");
            String rewritten = capture.step("rewrite", "rewrite", () -> ctx.questionRewriter().rewrite(conversation, question));
            out.put("rewritten_question", rewritten);
            out.putAll(answer(ctx, capture, rewritten, ctx.memoryService().buildMemoryContext(conversationId), versionIds));
        }
        return failedIf(capture, out, "Pipeline");
    }

    public static String summaryOf(Map<String, Object> row) {
        return String.valueOf(row.get("status"));
    }
}
