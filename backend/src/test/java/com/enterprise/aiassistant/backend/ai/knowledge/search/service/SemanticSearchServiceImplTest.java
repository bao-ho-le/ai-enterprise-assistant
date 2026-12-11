package com.enterprise.aiassistant.backend.ai.knowledge.search.service;

import com.enterprise.aiassistant.backend.ai.infrastructure.embedding.config.GeminiProperties;
import com.enterprise.aiassistant.backend.ai.infrastructure.embedding.helper.EmbeddingHelper;
import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.config.QdrantProperties;
import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.helper.VectorStoreHelper;
import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper;
import com.enterprise.aiassistant.backend.ai.knowledge.search.dto.request.SemanticSearchRequest;
import com.enterprise.aiassistant.backend.ai.knowledge.search.dto.response.SemanticSearchResult;
import com.enterprise.aiassistant.backend.ai.knowledge.search.helper.SearchHelper;
import com.enterprise.aiassistant.backend.ai.knowledge.search.mapper.SearchMapper;
import com.enterprise.aiassistant.backend.auth.service.CurrentUserService;
import com.enterprise.aiassistant.backend.common.exception.ErrorCode;
import com.enterprise.aiassistant.backend.common.exception.business_exception.AuthorizationException;
import com.enterprise.aiassistant.backend.common.exception.business_exception.EmbeddingException;
import com.enterprise.aiassistant.backend.common.exception.business_exception.VectorStoreException;
import com.enterprise.aiassistant.backend.document.entity.Document;
import com.enterprise.aiassistant.backend.document.entity.DocumentVersion;
import com.enterprise.aiassistant.backend.document.enums.DocumentStatus;
import com.enterprise.aiassistant.backend.document.repository.DocumentRepository;
import com.enterprise.aiassistant.backend.document.service.DocumentAuthorizationService;
import com.enterprise.aiassistant.backend.support.ErrorCodeAssertions;
import com.enterprise.aiassistant.backend.user.enums.Permission;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Set;

import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link SemanticSearchServiceImpl}: validation, authorization, hit filtering
 * (deleted document, stale version, unreadable document) and the search request sent to the
 * EmbeddingStore. Usage logging now happens in AIUsageListener (see AIUsageListenerTest).
 */
class SemanticSearchServiceImplTest {

    private static final float[] QUERY_VECTOR = {0.1f, 0.2f, 0.3f, 0.4f};

    private final EmbeddingModel embeddingModel = mock(EmbeddingModel.class);

    @SuppressWarnings("unchecked")
    private final EmbeddingStore<TextSegment> embeddingStore = mock(EmbeddingStore.class);

    private final DocumentRepository documentRepository = mock(DocumentRepository.class);

    private final DocumentAuthorizationService documentAuthorizationService =
            mock(DocumentAuthorizationService.class);

    private final CurrentUserService currentUserService = mock(CurrentUserService.class);

    private VectorStoreHelper vectorStoreHelper;

    private SemanticSearchServiceImpl service;

    @BeforeEach
    void setUp() {

        QdrantProperties qdrantProperties = new QdrantProperties();
        qdrantProperties.setScoreThreshold(0.65f);
        vectorStoreHelper = new VectorStoreHelper(qdrantProperties);

        VectorStoreMapper vectorStoreMapper = new VectorStoreMapper();

        service = new SemanticSearchServiceImpl(
                embeddingModel,
                new EmbeddingHelper(new GeminiProperties()),
                embeddingStore,
                vectorStoreHelper,
                vectorStoreMapper,
                documentRepository,
                new SearchHelper(),
                new SearchMapper(vectorStoreMapper),
                documentAuthorizationService,
                currentUserService
        );

        when(embeddingModel.embed(anyString())).thenReturn(Response.from(Embedding.from(QUERY_VECTOR)));
    }

    @Test
    void shouldRejectInvalidRequestBeforeEmbedding() {

        ErrorCodeAssertions.assertBusinessError(
                catchThrowable(() -> service.search(request("  ", null, null))),
                ErrorCode.SEARCH_KEYWORD_REQUIRED
        );

        verifyNoInteractions(embeddingModel, embeddingStore);
    }

    @Test
    void shouldRequireSemanticSearchPermission() {

        doThrow(new AuthorizationException(ErrorCode.PERMISSION_DENIED))
                .when(currentUserService).requirePermission(Permission.AI_SEMANTIC_SEARCH);

        ErrorCodeAssertions.assertBusinessError(
                catchThrowable(() -> service.search(request("contract", null, null))),
                ErrorCode.PERMISSION_DENIED
        );

        verifyNoInteractions(embeddingModel, embeddingStore);
    }

    @Test
    void shouldReturnEmptyResultsWhenVectorStoreHasNoHits() {

        returnHits();

        assertThat(service.search(request("contract", null, null))).isEmpty();

        EmbeddingSearchRequest searchRequest = capturedSearchRequest();
        assertThat(searchRequest.queryEmbedding().vector()).containsExactly(QUERY_VECTOR);
        assertThat(searchRequest.maxResults()).isEqualTo(10);
        assertThat(searchRequest.minScore()).isEqualTo(vectorStoreHelper.minScore());
    }

    @Test
    void shouldMapCurrentVersionHitForReadableActiveDocument() {

        Document document = readableDocument(100L, 200L, DocumentStatus.ACTIVE);

        returnHits(hit(100L, 200L));
        when(documentRepository.findAllById(Set.of(100L))).thenReturn(List.of(document));
        when(documentAuthorizationService.filterReadableDocumentIds(List.of(document)))
                .thenReturn(Set.of(100L));

        List<SemanticSearchResult> results = service.search(request("contract", 5, null));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getDocumentId()).isEqualTo(100L);
        assertThat(results.get(0).getVersionId()).isEqualTo(200L);
        assertThat(results.get(0).getContent()).isEqualTo("chunk content");
        assertThat(capturedSearchRequest().maxResults()).isEqualTo(5);
    }

    @Test
    void shouldFilterHitsFromDeletedDocuments() {

        Document deleted = readableDocument(101L, 201L, DocumentStatus.DELETED);

        returnHits(hit(101L, 201L));
        when(documentRepository.findAllById(Set.of(101L))).thenReturn(List.of(deleted));
        when(documentAuthorizationService.filterReadableDocumentIds(List.of()))
                .thenReturn(Set.of());

        assertThat(service.search(request("contract", 5, null))).isEmpty();
    }

    @Test
    void shouldFilterHitsFromPreviousVersions() {

        Document document = readableDocument(102L, 999L, DocumentStatus.ACTIVE);

        returnHits(hit(102L, 202L));
        when(documentRepository.findAllById(Set.of(102L))).thenReturn(List.of(document));
        when(documentAuthorizationService.filterReadableDocumentIds(List.of(document)))
                .thenReturn(Set.of(102L));

        assertThat(service.search(request("contract", 5, null))).isEmpty();
    }

    @Test
    void shouldFilterHitsFromDocumentsTheUserCannotRead() {

        Document document = readableDocument(103L, 203L, DocumentStatus.ACTIVE);

        returnHits(hit(103L, 203L));
        when(documentRepository.findAllById(Set.of(103L))).thenReturn(List.of(document));
        when(documentAuthorizationService.filterReadableDocumentIds(List.of(document)))
                .thenReturn(Set.of());

        assertThat(service.search(request("contract", 5, null))).isEmpty();
    }

    @Test
    void shouldFilterHitsWhenDocumentHasNoCurrentVersion() {

        Document document = Document.builder().id(104L).status(DocumentStatus.ACTIVE).build();

        returnHits(hit(104L, 204L));
        when(documentRepository.findAllById(Set.of(104L))).thenReturn(List.of(document));
        when(documentAuthorizationService.filterReadableDocumentIds(List.of(document)))
                .thenReturn(Set.of(104L));

        assertThat(service.search(request("contract", 5, null))).isEmpty();
    }

    @Test
    void shouldForwardDocumentIdFilterToVectorStore() {

        returnHits();

        service.search(request("contract", null, 55L));

        assertThat(capturedSearchRequest().filter())
                .isEqualTo(metadataKey(VectorStoreMapper.DOCUMENT_ID).isEqualTo(55L));
    }

    @Test
    void shouldRethrowWhenEmbeddingFails() {

        when(embeddingModel.embed("contract")).thenThrow(new RuntimeException("gemini down"));

        Throwable thrown = catchThrowable(() -> service.search(request("contract", null, null)));

        ErrorCodeAssertions.assertBusinessErrorOfType(thrown, EmbeddingException.class, ErrorCode.EMBEDDING_FAILED);

        verifyNoInteractions(embeddingStore);
    }

    @Test
    void shouldTranslateVectorSearchFailure() {

        when(embeddingStore.search(any())).thenThrow(new RuntimeException("boom"));

        ErrorCodeAssertions.assertBusinessErrorOfType(
                catchThrowable(() -> service.search(request("contract", null, null))),
                VectorStoreException.class,
                ErrorCode.VECTOR_SEARCH_FAILED
        );
    }

    @Test
    void shouldSkipDocumentLookupWhenThereAreNoHits() {

        returnHits();

        service.search(request("contract", null, null));

        verify(documentRepository, never()).findAllById(anyList());
        verifyNoInteractions(documentAuthorizationService);
    }

    @Test
    void shouldNotPassDocumentIdWhenRequestOmitsIt() {

        returnHits();

        service.search(request("contract", 3, null));

        EmbeddingSearchRequest searchRequest = capturedSearchRequest();
        assertThat(searchRequest.maxResults()).isEqualTo(3);
        assertThat(searchRequest.filter()).isNull();
    }

    // Bảo mật: Qdrant không biết phân quyền, nên service phải tự lọc lại trước khi trả kết quả.
    // Chỉ tài liệu 1 hợp lệ; tài liệu 2 đã xóa, tài liệu 3 không có quyền đọc, kết quả của tài liệu 4 thuộc version cũ.
    @Test
    void search_hitsFromInvalidDocuments_returnsOnlyReadableCurrentVersions() {
        Document valid = readableDocument(1L, 10L, DocumentStatus.ACTIVE);
        Document deleted = readableDocument(2L, 20L, DocumentStatus.DELETED);
        Document unreadable = readableDocument(3L, 30L, DocumentStatus.ACTIVE);
        Document newerVersion = readableDocument(4L, 41L, DocumentStatus.ACTIVE);

        returnHits(hit(1L, 10L), hit(2L, 20L), hit(3L, 30L), hit(4L, 40L));
        when(documentRepository.findAllById(any())).thenReturn(List.of(valid, deleted, unreadable, newerVersion));
        // Tài liệu đã xóa bị loại trước khi kiểm tra quyền
        when(documentAuthorizationService.filterReadableDocumentIds(List.of(valid, unreadable, newerVersion)))
                .thenReturn(Set.of(1L, 4L));

        assertThat(service.search(request("hợp đồng", null, null)))
                .extracting(SemanticSearchResult::getDocumentId)
                .containsExactly(1L);
    }

    // ===================== helpers =====================

    @SafeVarargs
    private void returnHits(EmbeddingMatch<TextSegment>... hits) {
        when(embeddingStore.search(any())).thenReturn(new EmbeddingSearchResult<>(List.of(hits)));
    }

    private EmbeddingSearchRequest capturedSearchRequest() {

        ArgumentCaptor<EmbeddingSearchRequest> captor = ArgumentCaptor.forClass(EmbeddingSearchRequest.class);
        verify(embeddingStore).search(captor.capture());

        return captor.getValue();
    }

    private static SemanticSearchRequest request(String keyword, Integer topK, Long documentId) {

        SemanticSearchRequest request = new SemanticSearchRequest();
        request.setKeyword(keyword);
        request.setTopK(topK);
        request.setDocumentId(documentId);

        return request;
    }

    private static Document readableDocument(Long id, Long currentVersionId, DocumentStatus status) {

        Document document = Document.builder()
                .id(id)
                .title("doc-" + id)
                .status(status)
                .build();

        document.setCurrentVersion(DocumentVersion.builder().id(currentVersionId).build());

        return document;
    }

    private static EmbeddingMatch<TextSegment> hit(Long documentId, Long versionId) {

        TextSegment segment = TextSegment.from("chunk content", new Metadata()
                .put(VectorStoreMapper.CHUNK_ID, 9L)
                .put(VectorStoreMapper.DOCUMENT_ID, documentId)
                .put(VectorStoreMapper.DOCUMENT_VERSION_ID, versionId)
                .put(VectorStoreMapper.PAGE_NUMBER, 1)
                .put(VectorStoreMapper.START_CHAR, 0)
                .put(VectorStoreMapper.END_CHAR, 10));

        return new EmbeddingMatch<>(0.95, "point-" + documentId, Embedding.from(QUERY_VECTOR), segment);
    }
}
