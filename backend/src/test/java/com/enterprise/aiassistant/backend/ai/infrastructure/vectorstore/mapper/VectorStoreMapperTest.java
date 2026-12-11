package com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper;

import com.enterprise.aiassistant.backend.document.entity.Document;
import com.enterprise.aiassistant.backend.document.entity.DocumentChunk;
import com.enterprise.aiassistant.backend.document.entity.DocumentVersion;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Unit tests for {@link VectorStoreMapper}: segment metadata (the Qdrant payload), point ids and
 * reading search hits back, for both EmbeddingMatch and RAG Content.
 */
class VectorStoreMapperTest {

    private final VectorStoreMapper mapper = new VectorStoreMapper();

    @Test
    void addChunkIdentity_savedChunk_addsIdsAndModelToMetadata() {

        TextSegment segment = TextSegment.from("chunk text", new Metadata().put(VectorStoreMapper.CHUNK_INDEX, 4));

        mapper.addChunkIdentity(segment, chunk(11L, 33L, 22L), "gemini-embedding-001");

        Metadata metadata = segment.metadata();
        assertThat(metadata.getLong(VectorStoreMapper.CHUNK_ID)).isEqualTo(11L);
        assertThat(metadata.getLong(VectorStoreMapper.DOCUMENT_ID)).isEqualTo(22L);
        assertThat(metadata.getLong(VectorStoreMapper.DOCUMENT_VERSION_ID)).isEqualTo(33L);
        assertThat(metadata.getString(VectorStoreMapper.EMBEDDING_MODEL)).isEqualTo("gemini-embedding-001");
        assertThat(metadata.getInteger(VectorStoreMapper.CHUNK_INDEX)).isEqualTo(4);
    }

    @Test
    void pointId_sameChunkId_returnsSameUuid() {

        TextSegment segment = TextSegment.from("text", new Metadata().put(VectorStoreMapper.CHUNK_ID, 77L));

        assertThat(mapper.pointId(segment)).isEqualTo(new UUID(0L, 77L).toString());
        assertThat(mapper.pointId(segment)).isEqualTo(mapper.pointId(segment));
    }

    @Test
    void matchAccessors_fullMetadata_returnAllFields() {

        EmbeddingMatch<TextSegment> match = match(fullMetadata(), 0.875);

        assertThat(mapper.chunkId(match)).isEqualTo(11L);
        assertThat(mapper.documentId(match)).isEqualTo(22L);
        assertThat(mapper.documentVersionId(match)).isEqualTo(33L);
        assertThat(mapper.pageNumber(match)).isEqualTo(2);
        assertThat(mapper.startChar(match)).isEqualTo(100);
        assertThat(mapper.endChar(match)).isEqualTo(250);
    }

    @Test
    void matchAccessors_missingKeys_returnNull() {

        EmbeddingMatch<TextSegment> match = match(new Metadata(), 0.5);

        assertThat(mapper.chunkId(match)).isNull();
        assertThat(mapper.documentId(match)).isNull();
        assertThat(mapper.pageNumber(match)).isNull();
    }

    @Test
    void cosineScore_relevanceScore_returnsCosine() {

        // relevance = (cosine + 1) / 2
        assertThat(mapper.cosineScore(match(fullMetadata(), 0.875))).isCloseTo(0.75, within(1e-9));
        assertThat(mapper.cosineScore(match(fullMetadata(), 0.5))).isCloseTo(0.0, within(1e-9));
    }

    @Test
    void contentAccessors_ragContent_returnIdsAndCosine() {

        Content content = Content.from(
                TextSegment.from("chunk text", fullMetadata()),
                Map.of(ContentMetadata.SCORE, 0.875)
        );

        assertThat(mapper.chunkId(content)).isEqualTo(11L);
        assertThat(mapper.documentVersionId(content)).isEqualTo(33L);
        assertThat(mapper.cosineScore(content)).isCloseTo(0.75, within(1e-9));
    }

    private static EmbeddingMatch<TextSegment> match(Metadata metadata, double relevanceScore) {

        return new EmbeddingMatch<>(relevanceScore, "id", Embedding.from(new float[]{1f}),
                TextSegment.from("chunk text", metadata));
    }

    private static Metadata fullMetadata() {

        return new Metadata()
                .put(VectorStoreMapper.CHUNK_ID, 11L)
                .put(VectorStoreMapper.DOCUMENT_ID, 22L)
                .put(VectorStoreMapper.DOCUMENT_VERSION_ID, 33L)
                .put(VectorStoreMapper.CHUNK_INDEX, 4)
                .put(VectorStoreMapper.PAGE_NUMBER, 2)
                .put(VectorStoreMapper.START_CHAR, 100)
                .put(VectorStoreMapper.END_CHAR, 250)
                .put(VectorStoreMapper.TOKEN_COUNT, 37)
                .put(VectorStoreMapper.EMBEDDING_MODEL, "gemini-embedding-001");
    }

    private static DocumentChunk chunk(Long chunkId, Long versionId, Long documentId) {

        Document document = Document.builder().id(documentId).build();
        DocumentVersion version = DocumentVersion.builder().id(versionId).document(document).build();

        return DocumentChunk.builder().id(chunkId).documentVersion(version).build();
    }
}
