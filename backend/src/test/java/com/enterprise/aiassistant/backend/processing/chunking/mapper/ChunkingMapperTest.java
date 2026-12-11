package com.enterprise.aiassistant.backend.processing.chunking.mapper;

import dev.langchain4j.data.segment.TextSegment;
import org.junit.jupiter.api.Test;

import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.CHUNK_INDEX;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.PAGE_NUMBER;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.START_CHAR;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.END_CHAR;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.TOKEN_COUNT;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link ChunkingMapper}.
 */
class ChunkingMapperTest {

    private final ChunkingMapper mapper = new ChunkingMapper();

    @Test
    void shouldMapAllChunkFieldsAndEstimateTokens() {

        TextSegment chunk = mapper.toTextSegment(3, "abcdefgh", 2, 10, 18);

        assertThat(chunk.metadata().getInteger(CHUNK_INDEX)).isEqualTo(3);
        assertThat(chunk.text()).isEqualTo("abcdefgh");
        assertThat(chunk.metadata().getInteger(PAGE_NUMBER)).isEqualTo(2);
        assertThat(chunk.metadata().getInteger(START_CHAR)).isEqualTo(10);
        assertThat(chunk.metadata().getInteger(END_CHAR)).isEqualTo(18);
        assertThat(chunk.metadata().getInteger(TOKEN_COUNT)).isEqualTo(2);
    }

    @Test
    void shouldEstimateZeroTokensForShortContent() {

        assertThat(mapper.toTextSegment(0, "abc", 1, 0, 3).metadata().getInteger(TOKEN_COUNT)).isZero();
    }

    @Test
    void shouldEstimateOneTokenForFourCharacters() {

        assertThat(mapper.toTextSegment(0, "abcd", 1, 0, 4).metadata().getInteger(TOKEN_COUNT)).isEqualTo(1);
    }
}
