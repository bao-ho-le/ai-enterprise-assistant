package com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.helper;

import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.config.QdrantProperties;
import com.enterprise.aiassistant.backend.common.exception.ErrorCode;
import com.enterprise.aiassistant.backend.common.exception.business_exception.VectorStoreException;
import com.enterprise.aiassistant.backend.support.ErrorCodeAssertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.within;

/**
 * Unit tests for {@link VectorStoreHelper}: score threshold conversion and error translation
 * around EmbeddingStore calls.
 */
class VectorStoreHelperTest {

    private VectorStoreHelper helper;

    @BeforeEach
    void setUp() {

        QdrantProperties properties = new QdrantProperties();
        properties.setScoreThreshold(0.6f);

        helper = new VectorStoreHelper(properties);
    }

    @Test
    void minScore_cosineThreshold_returnsRelevanceScore() {

        // relevance = (cosine + 1) / 2
        assertThat(helper.minScore()).isCloseTo(0.8, within(1e-6));
    }

    @Test
    void call_storeSucceeds_returnsResult() {

        assertThat(helper.call(ErrorCode.VECTOR_SEARCH_FAILED, () -> "hits")).isEqualTo("hits");
    }

    @Test
    void call_storeThrows_throwsVectorStoreExceptionWithGivenCode() {

        IllegalStateException cause = new IllegalStateException("qdrant down");

        Throwable thrown = catchThrowable(() -> helper.call(ErrorCode.VECTOR_UPSERT_FAILED, () -> {
            throw cause;
        }));

        ErrorCodeAssertions.assertBusinessErrorOfType(thrown, VectorStoreException.class, ErrorCode.VECTOR_UPSERT_FAILED);
        assertThat(thrown.getCause()).isSameAs(cause);
    }
}
