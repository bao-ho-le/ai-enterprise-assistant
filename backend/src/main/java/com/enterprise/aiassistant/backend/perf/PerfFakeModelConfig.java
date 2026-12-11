package com.enterprise.aiassistant.backend.perf;

import com.enterprise.aiassistant.backend.ai.analytics.usage.listener.AIUsageListener;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;

import java.nio.file.Path;
import java.util.Map;

// Chỉ bật ở profile "perf-fake". @Primary: mọi chỗ cần ChatModel/EmbeddingModel (AI Service, QuestionRewriter,
// Document QA) nhận bản giả thay cho Gemini, giống cách IntegrationTestBase thay model trong test; không
// phải sửa GeminiConfig. Bean Gemini thật vẫn được tạo (không gọi mạng lúc khởi tạo) và chỉ dùng để bổ sung
// cache embedding. Độ trễ mặc định là số giả định, đặt lại theo p50 đo được ở baseline (application-perf-fake.properties).
@Configuration
@Profile("perf-fake")
public class PerfFakeModelConfig {

    @Bean
    @Primary
    PerfFakeChatModel perfFakeChatModel(
            AIUsageListener aiUsageListener,
            @Value("${perf.fake.delay-ms.intent:700}") long intentDelay,
            @Value("${perf.fake.delay-ms.rewrite:900}") long rewriteDelay,
            @Value("${perf.fake.delay-ms.answer:3100}") long answerDelay,
            @Value("${perf.fake.delay-ms.compress:2000}") long compressDelay,
            @Value("${perf.fake.answer-chars:1200}") int answerChars
    ) {
        return new PerfFakeChatModel(
                Map.of(
                        PerfCallKind.INTENT, intentDelay,
                        PerfCallKind.REWRITE, rewriteDelay,
                        PerfCallKind.ANSWER, answerDelay,
                        PerfCallKind.COMPRESS, compressDelay
                ),
                answerChars,
                aiUsageListener
        );
    }

    @Bean
    @Primary
    PerfFakeEmbeddingModel perfFakeEmbeddingModel(
            AIUsageListener aiUsageListener,
            @Qualifier("embeddingModel") EmbeddingModel geminiEmbeddingModel,
            @Value("${perf.fake.embedding-cache-file:perf/embedding-cache.json}") String cacheFile,
            @Value("${perf.fake.record-missing-embeddings:false}") boolean recordMissing,
            @Value("${perf.fake.delay-ms.embedding:100}") long embeddingDelay
    ) {
        return new PerfFakeEmbeddingModel(
                Path.of(cacheFile),
                recordMissing ? geminiEmbeddingModel : null,
                embeddingDelay,
                aiUsageListener
        );
    }
}
