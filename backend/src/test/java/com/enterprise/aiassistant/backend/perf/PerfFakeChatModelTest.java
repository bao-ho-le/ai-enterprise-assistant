package com.enterprise.aiassistant.backend.perf;

import com.enterprise.aiassistant.backend.ai.chat.intent.enums.Intent;
import com.enterprise.aiassistant.backend.ai.infrastructure.llm.service.ChatAssistant;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.service.AiServices;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// LLM giả phải giữ request đi đúng luồng như Gemini thật: intent hợp lệ qua AI Service thật,
// viết lại câu hỏi trả nguyên câu của user (để tra đúng vector trong cache embedding).
class PerfFakeChatModelTest {

    private final PerfFakeChatModel model = new PerfFakeChatModel(
            Map.of(PerfCallKind.INTENT, 0L, PerfCallKind.REWRITE, 0L, PerfCallKind.ANSWER, 0L, PerfCallKind.COMPRESS, 0L),
            50,
            new ChatModelListener() {
            }
    );

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void classifyIntent_withoutIntentHeader_returnsDocumentQa() {
        ChatAssistant assistant = AiServices.create(ChatAssistant.class, model);

        assertThat(assistant.classifyIntent("Quy trình nghỉ phép thế nào?")).isEqualTo(Intent.DOCUMENT_QA);
    }

    @Test
    void classifyIntent_withGeneralChatHeader_returnsGeneralChat() {
        MDC.put(PerfRequestFilter.INTENT_MDC, "GENERAL_CHAT");
        ChatAssistant assistant = AiServices.create(ChatAssistant.class, model);

        assertThat(assistant.classifyIntent("Xin chào")).isEqualTo(Intent.GENERAL_CHAT);
    }

    @Test
    void doChat_rewritePrompt_returnsOriginalUserMessage() {
        String prompt = "You are a question rewriting component ...\n\nConversation context:\nNo previous conversation context.\n\n"
                + "Current user message:\nQuy trình nghỉ phép thế nào?";

        String text = model.chat(ChatRequest.builder().messages(UserMessage.from(prompt)).build()).aiMessage().text();

        assertThat(text).isEqualTo("Quy trình nghỉ phép thế nào?");
    }

    @Test
    void doChat_answerPrompt_returnsFillerOfConfiguredLength() {
        String text = model.chat(ChatRequest.builder().messages(UserMessage.from("Answer the question ...")).build())
                .aiMessage().text();

        assertThat(text).hasSizeLessThanOrEqualTo(50).isNotBlank();
    }
}
