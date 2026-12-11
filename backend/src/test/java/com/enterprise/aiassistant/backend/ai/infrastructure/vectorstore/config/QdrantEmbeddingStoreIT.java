package com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.config;

import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.helper.VectorStoreHelper;
import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.manager.QdrantCollectionManager;
import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper;
import com.enterprise.aiassistant.backend.common.exception.ErrorCode;
import com.enterprise.aiassistant.backend.support.ErrorCodeAssertions;
import com.enterprise.aiassistant.backend.support.QdrantContainerSupport;
import com.google.common.util.concurrent.Futures;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.within;

/**
 * Integration tests of the application's Qdrant EmbeddingStore (built by {@link QdrantConfig})
 * against a real Qdrant container, written and read the way DocumentProcessingService and
 * SemanticSearchServiceImpl do. Uses a dedicated collection
 * ({@value QdrantContainerSupport#COLLECTION_NAME}) with an 8-dimensional vector, never the
 * production collection.
 */
class QdrantEmbeddingStoreIT {

    private static QdrantClient client;

    private static QdrantProperties properties;

    private final VectorStoreMapper mapper = new VectorStoreMapper();

    private EmbeddingStore<TextSegment> store;

    private VectorStoreHelper helper;

    private QdrantCollectionManager collectionManager;

    @BeforeAll
    static void connect() {

        properties = QdrantContainerSupport.properties();

        client = new QdrantClient(QdrantGrpcClient.newBuilder(
                properties.getHost(),
                properties.getGrpcPort(),
                properties.getUseTls()
        ).build());

        QdrantContainerSupport.awaitReady(client);
    }

    @BeforeEach
    void setUp() {

        store = new QdrantConfig(properties).embeddingStore(client);
        helper = new VectorStoreHelper(properties);
        collectionManager = new QdrantCollectionManager(client, properties);

        recreateCollection();
    }

    @AfterEach
    void tearDown() {

        if (Futures.getUnchecked(client.collectionExistsAsync(properties.getCollectionName()))) {
            Futures.getUnchecked(client.deleteCollectionAsync(properties.getCollectionName()));
        }
    }

    @Test
    void shouldInitializeCollectionIdempotently() {

        // The collection already exists because setUp() recreated it; a second call must not fail.
        collectionManager.initialize();
        collectionManager.initialize();

        assertThat(Futures.getUnchecked(client.collectionExistsAsync(properties.getCollectionName())))
                .isTrue();
    }

    @Test
    void shouldCreateCollectionWhenMissing() {

        Futures.getUnchecked(client.deleteCollectionAsync(properties.getCollectionName()));

        collectionManager.initialize();

        assertThat(Futures.getUnchecked(client.collectionExistsAsync(properties.getCollectionName())))
                .isTrue();
    }

    @Test
    void shouldUpsertAndRetrieveByCosineSimilarity() {

        float[] target = unitVector(0);

        upsert(
                segment(1L, 10L, "target"), target,
                segment(2L, 10L, "neighbour"), unitVector(1)
        );

        List<EmbeddingMatch<TextSegment>> results = search(target, 5, null);

        assertThat(results).isNotEmpty();
        assertThat(mapper.chunkId(results.get(0))).isEqualTo(1L);
        assertThat(mapper.cosineScore(results.get(0))).isCloseTo(1.0, within(1e-4));
        assertThat(results.get(0).embedded().text()).isEqualTo("target");
    }

    @Test
    void shouldOrderResultsByDescendingScore() {

        // Every component stays positive so all cosine similarities are > 0 and survive the
        // 0.0 score threshold used by the test configuration.
        float[] query = blendedVector(1.0f);

        upsert(
                segment(1L, 10L, "far"), blendedVector(0.1f),
                segment(2L, 10L, "exact"), blendedVector(0.9f),
                segment(3L, 10L, "neighbour"), blendedVector(0.5f)
        );

        List<EmbeddingMatch<TextSegment>> results = search(query, 3, null);

        assertThat(results).hasSize(3);
        assertThat(mapper.chunkId(results.get(0))).isEqualTo(2L);
        assertThat(mapper.chunkId(results.get(2))).isEqualTo(1L);

        for (int i = 1; i < results.size(); i++) {
            assertThat(results.get(i - 1).score())
                    .isGreaterThanOrEqualTo(results.get(i).score());
        }
    }

    @Test
    void shouldFilterByDocumentId() {

        upsert(
                segment(1L, 100L, "doc-100"), unitVector(0),
                segment(2L, 200L, "doc-200"), unitVector(0)
        );

        List<EmbeddingMatch<TextSegment>> results = search(
                unitVector(0), 10, metadataKey(VectorStoreMapper.DOCUMENT_ID).isEqualTo(200L));

        assertThat(results).hasSize(1);
        assertThat(mapper.documentId(results.get(0))).isEqualTo(200L);
        assertThat(results.get(0).embedded().text()).isEqualTo("doc-200");
    }

    @Test
    void shouldRoundTripEveryPayloadField() {

        TextSegment segment = TextSegment.from("payload round trip", new Metadata()
                .put(VectorStoreMapper.CHUNK_ID, 55L)
                .put(VectorStoreMapper.DOCUMENT_ID, 66L)
                .put(VectorStoreMapper.DOCUMENT_VERSION_ID, 77L)
                .put(VectorStoreMapper.CHUNK_INDEX, 3)
                .put(VectorStoreMapper.PAGE_NUMBER, 4)
                .put(VectorStoreMapper.START_CHAR, 100)
                .put(VectorStoreMapper.END_CHAR, 250)
                .put(VectorStoreMapper.TOKEN_COUNT, 37)
                .put(VectorStoreMapper.EMBEDDING_MODEL, "deterministic-test-embedding"));

        upsert(segment, unitVector(0));

        EmbeddingMatch<TextSegment> result = search(
                unitVector(0), 1, metadataKey(VectorStoreMapper.DOCUMENT_ID).isEqualTo(66L)).get(0);

        Metadata metadata = result.embedded().metadata();
        assertThat(result.embeddingId()).isEqualTo(mapper.pointId(segment));
        assertThat(result.embedded().text()).isEqualTo("payload round trip");
        assertThat(mapper.chunkId(result)).isEqualTo(55L);
        assertThat(mapper.documentId(result)).isEqualTo(66L);
        assertThat(mapper.documentVersionId(result)).isEqualTo(77L);
        assertThat(metadata.getInteger(VectorStoreMapper.CHUNK_INDEX)).isEqualTo(3);
        assertThat(mapper.pageNumber(result)).isEqualTo(4);
        assertThat(mapper.startChar(result)).isEqualTo(100);
        assertThat(mapper.endChar(result)).isEqualTo(250);
        assertThat(metadata.getInteger(VectorStoreMapper.TOKEN_COUNT)).isEqualTo(37);
        assertThat(metadata.getString(VectorStoreMapper.EMBEDDING_MODEL)).isEqualTo("deterministic-test-embedding");
    }

    @Test
    void shouldReturnEmptyListWhenCollectionIsEmpty() {

        assertThat(search(unitVector(0), 5, null)).isEmpty();
    }

    @Test
    void shouldRejectQueryWithWrongDimension() {

        ErrorCodeAssertions.assertBusinessError(
                catchThrowable(() -> search(new float[]{1f, 2f}, 5, null)),
                ErrorCode.VECTOR_SEARCH_FAILED
        );
    }

    @Test
    void shouldRejectUpsertWithWrongDimension() {

        ErrorCodeAssertions.assertBusinessError(
                catchThrowable(() -> upsert(segment(1L, 1L, "wrong"), new float[]{1f})),
                ErrorCode.VECTOR_UPSERT_FAILED
        );
    }

    // ===================== helpers =====================

    private void recreateCollection() {

        String collection = properties.getCollectionName();

        if (Futures.getUnchecked(client.collectionExistsAsync(collection))) {
            Futures.getUnchecked(client.deleteCollectionAsync(collection));
        }

        collectionManager.initialize();
    }

    // Ghi giống DocumentProcessingService: id = pointId(segment), lỗi bọc qua VectorStoreHelper.
    // Tham số xen kẽ: segment, vector, segment, vector...
    private void upsert(Object... segmentsAndVectors) {

        List<TextSegment> segments = new java.util.ArrayList<>();
        List<Embedding> embeddings = new java.util.ArrayList<>();

        for (int i = 0; i < segmentsAndVectors.length; i += 2) {
            segments.add((TextSegment) segmentsAndVectors[i]);
            embeddings.add(Embedding.from((float[]) segmentsAndVectors[i + 1]));
        }

        helper.call(ErrorCode.VECTOR_UPSERT_FAILED, () -> {
            store.addAll(segments.stream().map(mapper::pointId).toList(), embeddings, segments);
            return null;
        });
    }

    // Tìm giống SemanticSearchServiceImpl: minScore lấy từ VectorStoreHelper, lỗi bọc qua VectorStoreHelper.
    private List<EmbeddingMatch<TextSegment>> search(float[] query, int maxResults, Filter filter) {

        EmbeddingSearchRequest request = EmbeddingSearchRequest.builder()
                .queryEmbedding(Embedding.from(query))
                .maxResults(maxResults)
                .minScore(helper.minScore())
                .filter(filter)
                .build();

        return helper.call(ErrorCode.VECTOR_SEARCH_FAILED, () -> store.search(request).matches());
    }

    private static TextSegment segment(Long chunkId, Long documentId, String content) {

        return TextSegment.from(content, new Metadata()
                .put(VectorStoreMapper.CHUNK_ID, chunkId)
                .put(VectorStoreMapper.DOCUMENT_ID, documentId)
                .put(VectorStoreMapper.DOCUMENT_VERSION_ID, 1L));
    }

    /**
     * Deterministic unit vector: component {@code index} is 1, everything else 0.
     */
    private static float[] unitVector(int index) {

        float[] vector = new float[QdrantContainerSupport.VECTOR_SIZE];

        vector[index] = 1f;

        return vector;
    }

    /**
     * Vector with a configurable first component and 0.2 elsewhere, so the cosine similarity to
     * another blended vector is strictly positive and ordered by the first component.
     */
    private static float[] blendedVector(float firstComponent) {

        float[] vector = new float[QdrantContainerSupport.VECTOR_SIZE];

        Arrays.fill(vector, 0.2f);
        vector[0] = firstComponent;

        return vector;
    }
}
