package com.enterprise.aiassistant.backend.support;

import dev.langchain4j.model.embedding.EmbeddingModel;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Replaces the Gemini embedding client with the deterministic offline implementation inside
 * integration tests. No API key is read and no network call is made.
 */
@TestConfiguration
public class DeterministicEmbeddingTestConfig {

    @Bean
    @Primary
    public EmbeddingModel deterministicEmbeddingModel() {
        return new DeterministicEmbeddingModel(QdrantContainerSupport.VECTOR_SIZE);
    }
}
