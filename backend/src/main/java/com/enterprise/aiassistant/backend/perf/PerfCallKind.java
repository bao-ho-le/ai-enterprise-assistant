package com.enterprise.aiassistant.backend.perf;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormatType;

// Loại của một lượt gọi chat model, dùng cho phép đo hiệu năng: AIUsageListener ghi kèm loại vào log
// thời gian (để tách thời gian từng bước), PerfFakeChatModel dựa vào đó để trả lời đúng luồng.
// Nhận diện theo chính request gửi đi nên không phải sửa các service gọi model.
public enum PerfCallKind {

    // classifyIntent: AI Service trả enum nên request có response format JSON schema (xem GeminiConfig)
    INTENT,
    // QuestionRewriter, prompt question-rewrite.txt
    REWRITE,
    // ChatAssistant.compressMemory, prompt conversation-memory-summary.txt
    COMPRESS,
    // Mọi lượt còn lại: trả lời Document QA, general chat, summary, generation
    ANSWER;

    static final String REWRITE_MARKER = "question rewriting component";
    static final String COMPRESS_MARKER = "Compress the conversation context";

    public static PerfCallKind of(ChatRequest request) {

        if (request.responseFormat() != null && request.responseFormat().type() == ResponseFormatType.JSON) {
            return INTENT;
        }

        String prompt = lastUserText(request);

        if (prompt.contains(REWRITE_MARKER)) {
            return REWRITE;
        }
        if (prompt.contains(COMPRESS_MARKER)) {
            return COMPRESS;
        }
        return ANSWER;
    }

    static String lastUserText(ChatRequest request) {

        for (int i = request.messages().size() - 1; i >= 0; i--) {
            ChatMessage message = request.messages().get(i);
            if (message instanceof UserMessage userMessage && userMessage.hasSingleText()) {
                return userMessage.singleText();
            }
        }
        return "";
    }
}
