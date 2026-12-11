package com.enterprise.aiassistant.backend.ai.infrastructure.embedding.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gemini")
@Getter
@Setter
public class GeminiProperties {

    private String apiKey;

    private String embeddingModel;

    // gemini.embedding-max-retries: mặc định 2 như thư viện, profile "perf" đặt 0 (xem GeminiConfig)
    private int embeddingMaxRetries = 2;

}