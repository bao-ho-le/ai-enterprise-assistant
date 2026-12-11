package com.enterprise.aiassistant.backend.ai.infrastructure.embedding.helper;

import com.enterprise.aiassistant.backend.ai.analytics.usage.listener.AIUsageListener;
import com.enterprise.aiassistant.backend.ai.infrastructure.embedding.config.GeminiEmbeddingModelConfig;
import com.enterprise.aiassistant.backend.ai.infrastructure.embedding.config.GeminiProperties;
import com.enterprise.aiassistant.backend.common.exception.ErrorCode;
import com.enterprise.aiassistant.backend.common.exception.business_exception.EmbeddingException;
import com.enterprise.aiassistant.backend.support.ErrorCodeAssertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

/**
 * Unit tests for {@link EmbeddingHelper} (model name and error translation around EmbeddingModel
 * calls) and the Gemini EmbeddingModel bean.
 */
class EmbeddingHelperTest {

    private GeminiProperties properties;

    private EmbeddingHelper helper;

    @BeforeEach
    void setUp() {

        properties = new GeminiProperties();
        properties.setApiKey("test-key-not-used");
        properties.setEmbeddingModel("gemini-embedding-001");

        helper = new EmbeddingHelper(properties);
    }

    @Test
    void call_modelSucceeds_returnsResult() {

        assertThat(helper.call(() -> "embedding")).isEqualTo("embedding");
    }

    @Test
    void call_modelThrows_throwsEmbeddingFailed() {

        Throwable thrown = catchThrowable(() -> helper.call(() -> {
            throw new IllegalStateException("provider down");
        }));

        ErrorCodeAssertions.assertBusinessErrorOfType(thrown, EmbeddingException.class, ErrorCode.EMBEDDING_FAILED);
        assertThat(thrown.getCause()).hasMessage("provider down");
    }

    @Test
    void getModelName_configuredModel_returnsModelName() {

        assertThat(helper.getModelName()).isEqualTo("gemini-embedding-001");
    }

    @Test
    void embeddingModel_configuredProperties_buildsBean() {

        GeminiEmbeddingModelConfig config = new GeminiEmbeddingModelConfig(properties);

        assertThat(config.embeddingModel(mock(AIUsageListener.class))).isNotNull();
    }
}
