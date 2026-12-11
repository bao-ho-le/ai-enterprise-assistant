package com.enterprise.aiassistant.backend.ai.analytics.usage.listener;

import com.enterprise.aiassistant.backend.ai.analytics.usage.dto.request.AIUsageLogRequest;
import com.enterprise.aiassistant.backend.ai.analytics.usage.enums.AIUsageStatus;
import com.enterprise.aiassistant.backend.ai.analytics.usage.service.AIUsageLogService;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.embedding.listener.EmbeddingModelErrorContext;
import dev.langchain4j.model.embedding.listener.EmbeddingModelListener;
import dev.langchain4j.model.embedding.listener.EmbeddingModelRequestContext;
import dev.langchain4j.model.embedding.listener.EmbeddingModelResponseContext;
import dev.langchain4j.model.output.TokenUsage;
import com.enterprise.aiassistant.backend.perf.PerfCallKind;
import com.enterprise.aiassistant.backend.perf.PerfRequestFilter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

// Ghi AI usage log cho mọi lượt gọi Gemini, gắn vào ChatModel (GeminiConfig) và EmbeddingModel
// (GeminiEmbeddingModelConfig) nên không phụ thuộc lời gọi đi từ AI Service, ChatModel hay luồng RAG.
// Loại thao tác và conversation/generation lấy từ AIUsageContext. LangChain4j bỏ qua lỗi ném ra từ
// listener, nên ghi log lỗi không làm hỏng lượt gọi AI.
@Slf4j
@Component
@RequiredArgsConstructor
public class AIUsageListener implements ChatModelListener, EmbeddingModelListener {

    // Ước lượng token: ~4 ký tự/token (cùng quy ước với ChunkingMapper.CHARS_PER_TOKEN).
    private static final int CHARS_PER_TOKEN = 4;

    // Log thời gian từng lượt gọi model cho phép đo hiệu năng; chỉ bật ở profile "perf"
    // (logging.level.perf=DEBUG), ngoài profile đó không ghi gì.
    private static final Logger PERF_LOG = LoggerFactory.getLogger("perf");
    private static final String START_NANOS = "perf.startNanos";

    private final AIUsageLogService aiUsageLogService;

    @Override
    public void onRequest(ChatModelRequestContext context) {
        markStart(context.attributes());
    }

    @Override
    public void onRequest(EmbeddingModelRequestContext context) {
        markStart(context.attributes());
    }

    @Override
    public void onResponse(ChatModelResponseContext context) {

        TokenUsage tokenUsage = context.chatResponse().tokenUsage();
        String responseModel = context.chatResponse().metadata().modelName();

        logTiming(context.attributes(), PerfCallKind.of(context.chatRequest()).name(), AIUsageStatus.SUCCESS,
                tokenUsage != null ? tokenUsage.inputTokenCount() : null,
                tokenUsage != null ? tokenUsage.outputTokenCount() : null);

        logUsage(
                responseModel != null ? responseModel : context.chatRequest().modelName(),
                tokenUsage != null ? tokenUsage.inputTokenCount() : null,
                tokenUsage != null ? tokenUsage.outputTokenCount() : null,
                AIUsageStatus.SUCCESS,
                null
        );
    }

    @Override
    public void onError(ChatModelErrorContext context) {
        logTiming(context.attributes(), PerfCallKind.of(context.chatRequest()).name(), AIUsageStatus.FAILED, null, null);
        logUsage(context.chatRequest().modelName(), null, null, AIUsageStatus.FAILED, context.error().getMessage());
    }

    @Override
    public void onResponse(EmbeddingModelResponseContext context) {
        logTiming(context.attributes(), "EMBEDDING", AIUsageStatus.SUCCESS, null, 0);
        logUsage(
                context.embeddingModel().modelName(),
                embeddingInputTokens(context.response().tokenUsage(), context.textSegments()),
                0, // Nhà cung cấp Google Gemini không tính phí token đầu ra cho model embedding này
                AIUsageStatus.SUCCESS,
                null
        );
    }

    @Override
    public void onError(EmbeddingModelErrorContext context) {
        logTiming(context.attributes(), "EMBEDDING", AIUsageStatus.FAILED, null, 0);
        logUsage(context.embeddingModel().modelName(), null, 0, AIUsageStatus.FAILED, context.error().getMessage());
    }


    // Helper

    private static void markStart(Map<Object, Object> attributes) {
        if (PERF_LOG.isDebugEnabled()) {
            attributes.put(START_NANOS, System.nanoTime());
        }
    }

    // Thời gian đo từ onRequest tới onResponse/onError, đã gồm cả các lần retry của thư viện Gemini
    // (retry nằm trong doChat/doEmbed). requestId lấy từ MDC do PerfRequestFilter đặt.
    private static void logTiming(Map<Object, Object> attributes, String kind, AIUsageStatus status,
                                  Integer inputTokens, Integer outputTokens) {

        if (!PERF_LOG.isDebugEnabled() || !(attributes.get(START_NANOS) instanceof Long start)) {
            return;
        }

        Long conversationId = AIUsageContext.current().map(AIUsageContext::getConversationId).orElse(null);

        PERF_LOG.debug("call requestId={} conversationId={} kind={} status={} durationMs={} inputTokens={} outputTokens={}",
                MDC.get(PerfRequestFilter.REQUEST_ID_MDC), conversationId, kind, status,
                (System.nanoTime() - start) / 1_000_000, inputTokens, outputTokens);
    }

    // Lời gọi nằm ngoài AIUsageContext không có conversationType (bắt buộc) nên không ghi được;
    // cảnh báo để phát hiện luồng mới quên mở context.
    private void logUsage(String model, Integer inputTokens, Integer outputTokens, AIUsageStatus status, String errorMessage) {

        AIUsageContext usageContext = AIUsageContext.current().orElse(null);

        if (usageContext == null) {
            log.warn("AI call made outside an AIUsageContext, usage not logged (model {})", model);
            return;
        }

        aiUsageLogService.logAiUsage(AIUsageLogRequest.builder()
                .conversationType(usageContext.getConversationType())
                .conversationId(usageContext.getConversationId())
                .generationId(usageContext.getGenerationId())
                .model(model)
                .inputTokens(inputTokens)
                .outputTokens(outputTokens)
                .status(status)
                .errorMessage(errorMessage)
                .build());
    }

    // GoogleAiEmbeddingModel không gắn TokenUsage cho embedding, nên ước lượng theo số ký tự của từng
    // đoạn rồi cộng lại, để usage log vẫn có số token khác 0.
    private Integer embeddingInputTokens(TokenUsage tokenUsage, List<TextSegment> segments) {

        if (tokenUsage != null) {
            return tokenUsage.inputTokenCount();
        }

        return segments.stream()
                .mapToInt(segment -> Math.max(1, segment.text().length() / CHARS_PER_TOKEN))
                .sum();
    }
}
