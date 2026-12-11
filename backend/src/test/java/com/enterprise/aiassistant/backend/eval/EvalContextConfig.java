package com.enterprise.aiassistant.backend.eval;

import com.enterprise.aiassistant.backend.ai.analytics.usage.listener.AIUsageListener;
import com.enterprise.aiassistant.backend.ai.chat.conversation.helper.AIConversationHelper;
import com.enterprise.aiassistant.backend.ai.chat.intent.service.IntentClassifierImpl;
import com.enterprise.aiassistant.backend.ai.chat.memory.helper.ConversationMemoryHelper;
import com.enterprise.aiassistant.backend.ai.chat.message.helper.AIMessageHelper;
import com.enterprise.aiassistant.backend.ai.infrastructure.embedding.config.GeminiEmbeddingModelConfig;
import com.enterprise.aiassistant.backend.ai.infrastructure.embedding.config.GeminiProperties;
import com.enterprise.aiassistant.backend.ai.infrastructure.embedding.helper.EmbeddingHelper;
import com.enterprise.aiassistant.backend.ai.infrastructure.llm.config.GeminiConfig;
import com.enterprise.aiassistant.backend.ai.infrastructure.llm.helper.LLMHelper;
import com.enterprise.aiassistant.backend.ai.infrastructure.prompt.service.PromptBuilderService;
import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.config.QdrantConfig;
import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.config.QdrantProperties;
import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.helper.VectorStoreHelper;
import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper;
import com.enterprise.aiassistant.backend.ai.knowledge.generation.handler.EmailGenerationHandler;
import com.enterprise.aiassistant.backend.ai.knowledge.generation.handler.FormGenerationHandler;
import com.enterprise.aiassistant.backend.ai.knowledge.generation.helper.GenerationHelper;
import com.enterprise.aiassistant.backend.ai.knowledge.qa.config.DocumentQAConfig;
import com.enterprise.aiassistant.backend.ai.knowledge.qa.service.QuestionRewriter;
import com.enterprise.aiassistant.backend.eval.support.EvalConversationMemoryService;
import com.enterprise.aiassistant.backend.eval.support.EvalUsageRecorder;
import com.enterprise.aiassistant.backend.eval.support.StageTimingPostProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;

// Spring context tối thiểu cho module đánh giá: chỉ nạp các bean AI THẬT của ứng dụng (Gemini chat +
// embedding, Qdrant, prompt, intent, rewriter, RAG Document QA, generation handler, trích xuất/chia chunk)
// mà không cần PostgreSQL/MinIO/Security. Không có auto-configuration nên không mở kết nối DB.
//
// Chỉ 2 chỗ thay cho phần phụ thuộc DB, KHÔNG thay phần AI:
//   - EvalUsageRecorder thay AIUsageLogService: nhận đúng các bản ghi usage mà AIUsageListener (thật)
//     gửi ra, ghi vào kết quả đánh giá thay vì bảng ai_usage_logs.
//   - EvalConversationMemoryService thay ConversationMemoryService: trả memory dựng từ lịch sử hội thoại
//     trong dataset, cùng định dạng ConversationMemoryHelper của ứng dụng.
// StageTimingPostProcessor bọc ChatModel/EmbeddingModel/EmbeddingStore bằng proxy chỉ đo thời gian rồi
// chuyển nguyên lời gọi cho bean thật.
@TestConfiguration
@EnableConfigurationProperties({QdrantProperties.class, GeminiProperties.class})
@Import({
        GeminiConfig.class,
        GeminiEmbeddingModelConfig.class,
        AIUsageListener.class,
        QdrantConfig.class,
        VectorStoreHelper.class,
        VectorStoreMapper.class,
        EmbeddingHelper.class,
        LLMHelper.class,
        PromptBuilderService.class,
        DocumentQAConfig.class,
        AIMessageHelper.class,
        AIConversationHelper.class,
        ConversationMemoryHelper.class,
        IntentClassifierImpl.class,
        QuestionRewriter.class,
        GenerationHelper.class,
        EmailGenerationHandler.class,
        FormGenerationHandler.class,
        EvalUsageRecorder.class,
        EvalConversationMemoryService.class
})
@ComponentScan(basePackages = {
        "com.enterprise.aiassistant.backend.processing.extraction",
        "com.enterprise.aiassistant.backend.processing.chunking"
})
public class EvalContextConfig {

    // static để BeanPostProcessor được tạo trước các bean cần bọc.
    @Bean
    public static BeanPostProcessor stageTimingPostProcessor() {
        return new StageTimingPostProcessor();
    }
}
