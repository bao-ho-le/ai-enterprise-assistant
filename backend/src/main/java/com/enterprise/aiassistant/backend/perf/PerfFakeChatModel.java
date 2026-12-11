package com.enterprise.aiassistant.backend.perf;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import org.slf4j.MDC;

import java.util.List;
import java.util.Map;
import java.util.Set;

// LLM giả cho phép thử tăng tải (profile "perf-fake"): không gọi mạng, chỉ ngủ một khoảng cố định theo
// loại lượt gọi rồi trả câu trả lời soạn sẵn. Phần còn lại của hệ thống (transaction, DB connection,
// Qdrant, usage log) chạy như thật, nên đo được backend khi nhiều request cùng chờ LLM mà không tốn quota.
// Câu trả lời phải giữ request đi đúng luồng như với Gemini:
//   INTENT  -> intent hợp lệ, lấy từ header X-Perf-Intent (mặc định DOCUMENT_QA)
//   REWRITE -> trả nguyên câu hỏi của user, để embedding tra đúng vector trong cache
//   còn lại -> văn bản có độ dài cố định (perf.fake.answer-chars), gần với câu trả lời thật
public class PerfFakeChatModel implements ChatModel {

    static final String MODEL_NAME = "perf-fake-llm";

    private static final String DEFAULT_INTENT = "DOCUMENT_QA";
    private static final String CURRENT_MESSAGE_LABEL = "Current user message:";
    // Cùng quy ước ~4 ký tự/token với AIUsageListener
    private static final int CHARS_PER_TOKEN = 4;

    private final Map<PerfCallKind, Long> delayMs;
    private final String answer;
    private final List<ChatModelListener> listeners;

    public PerfFakeChatModel(Map<PerfCallKind, Long> delayMs, int answerChars, ChatModelListener listener) {
        this.delayMs = Map.copyOf(delayMs);
        this.answer = filler(answerChars);
        this.listeners = List.of(listener);
    }

    @Override
    public ChatResponse doChat(ChatRequest request) {

        PerfCallKind kind = PerfCallKind.of(request);
        sleep(delayMs.getOrDefault(kind, 0L));

        String prompt = PerfCallKind.lastUserText(request);
        String text = switch (kind) {
            case INTENT -> "{\"value\":\"" + intent() + "\"}";
            case REWRITE -> currentUserMessage(prompt);
            case COMPRESS, ANSWER -> answer;
        };

        return ChatResponse.builder()
                .aiMessage(AiMessage.from(text))
                .modelName(MODEL_NAME)
                .tokenUsage(new TokenUsage(tokens(prompt), tokens(text)))
                .build();
    }

    @Override
    public List<ChatModelListener> listeners() {
        return listeners;
    }

    // Giống Gemini thật (GeminiConfig): có capability này thì AI Service classifyIntent mới gửi kèm
    // JSON schema, nhờ đó PerfCallKind nhận ra lượt gọi INTENT.
    @Override
    public Set<Capability> supportedCapabilities() {
        return Set.of(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
    }


    // Helper

    private static String intent() {
        String intent = MDC.get(PerfRequestFilter.INTENT_MDC);
        return intent != null ? intent : DEFAULT_INTENT;
    }

    // Prompt question-rewrite.txt kết thúc bằng "Current user message:\n{{query}}"
    private static String currentUserMessage(String prompt) {
        int index = prompt.lastIndexOf(CURRENT_MESSAGE_LABEL);
        return index < 0 ? prompt : prompt.substring(index + CURRENT_MESSAGE_LABEL.length()).trim();
    }

    private static String filler(int chars) {
        String sentence = "Đây là câu trả lời giả dùng cho phép đo hiệu năng, không mang nội dung thật. ";
        return sentence.repeat(chars / sentence.length() + 1).substring(0, chars).trim();
    }

    private static int tokens(String text) {
        return Math.max(1, text.length() / CHARS_PER_TOKEN);
    }

    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Fake model interrupted", e);
        }
    }
}
