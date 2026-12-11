package com.enterprise.aiassistant.backend.ai.knowledge.search.mapper;

import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper;
import com.enterprise.aiassistant.backend.ai.knowledge.search.dto.response.SemanticSearchResult;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Unit tests for {@link SearchMapper}: vector store hit to API response mapping.
 */
class SearchMapperTest {

    private final SearchMapper mapper = new SearchMapper(new VectorStoreMapper());

    @Test
    void shouldMapEveryPayloadField() {

        EmbeddingMatch<TextSegment> hit = new EmbeddingMatch<>(
                relevance(0.87),
                "point-1",
                Embedding.from(new float[]{1f}),
                TextSegment.from("matched text", new Metadata()
                        .put(VectorStoreMapper.CHUNK_ID, 10L)
                        .put(VectorStoreMapper.DOCUMENT_ID, 20L)
                        .put(VectorStoreMapper.DOCUMENT_VERSION_ID, 30L)
                        .put(VectorStoreMapper.CHUNK_INDEX, 2)
                        .put(VectorStoreMapper.PAGE_NUMBER, 5)
                        .put(VectorStoreMapper.START_CHAR, 100)
                        .put(VectorStoreMapper.END_CHAR, 200))
        );

        SemanticSearchResult result = mapper.toSemanticSearchResult(hit);

        assertThat(result.getDocumentId()).isEqualTo(20L);
        assertThat(result.getVersionId()).isEqualTo(30L);
        assertThat(result.getChunkId()).isEqualTo(10L);
        assertThat(result.getScore()).isCloseTo(0.87, within(1e-9));
        assertThat(result.getPage()).isEqualTo(5);
        assertThat(result.getStartChar()).isEqualTo(100);
        assertThat(result.getEndChar()).isEqualTo(200);
        assertThat(result.getContent()).isEqualTo("matched text");
    }

    @Test
    void shouldPreserveInputOrder() {

        List<SemanticSearchResult> results = mapper.toSemanticSearchResults(List.of(
                hit(1L, 0.9),
                hit(2L, 0.8),
                hit(3L, 0.7)
        ));

        assertThat(results).extracting(SemanticSearchResult::getDocumentId).containsExactly(1L, 2L, 3L);
        assertThat(results.get(0).getScore()).isCloseTo(0.9, within(1e-9));
        assertThat(results.get(1).getScore()).isCloseTo(0.8, within(1e-9));
        assertThat(results.get(2).getScore()).isCloseTo(0.7, within(1e-9));
    }

    @Test
    void shouldReturnEmptyListForNoHits() {

        assertThat(mapper.toSemanticSearchResults(List.of())).isEmpty();
    }

    // EmbeddingStore trả relevance = (cosine + 1) / 2; SearchMapper đổi ngược về cosine.
    private static double relevance(double cosine) {
        return (cosine + 1) / 2;
    }

    private static EmbeddingMatch<TextSegment> hit(Long documentId, double cosine) {

        return new EmbeddingMatch<>(
                relevance(cosine),
                "point-" + documentId,
                Embedding.from(new float[]{1f}),
                TextSegment.from("text", new Metadata().put(VectorStoreMapper.DOCUMENT_ID, documentId))
        );
    }
}
