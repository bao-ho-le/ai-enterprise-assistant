package com.enterprise.aiassistant.backend.eval.component;

import com.enterprise.aiassistant.backend.ai.chat.intent.service.IntentClassifier;
import com.enterprise.aiassistant.backend.ai.chat.memory.helper.ConversationMemoryHelper;
import com.enterprise.aiassistant.backend.ai.infrastructure.embedding.helper.EmbeddingHelper;
import com.enterprise.aiassistant.backend.ai.infrastructure.llm.helper.LLMHelper;
import com.enterprise.aiassistant.backend.ai.infrastructure.prompt.service.PromptBuilderService;
import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.config.QdrantProperties;
import com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper;
import com.enterprise.aiassistant.backend.ai.knowledge.generation.handler.EmailGenerationHandler;
import com.enterprise.aiassistant.backend.ai.knowledge.generation.handler.FormGenerationHandler;
import com.enterprise.aiassistant.backend.ai.knowledge.generation.helper.GenerationHelper;
import com.enterprise.aiassistant.backend.ai.knowledge.qa.service.DocumentQAAssistant;
import com.enterprise.aiassistant.backend.ai.knowledge.qa.service.QuestionRewriter;
import com.enterprise.aiassistant.backend.eval.support.Corpus;
import com.enterprise.aiassistant.backend.eval.support.EvalConversationMemoryService;
import com.enterprise.aiassistant.backend.eval.support.EvalSettings;
import com.enterprise.aiassistant.backend.processing.chunking.service.ChunkingService;
import com.enterprise.aiassistant.backend.processing.extraction.service.TextExtractionService;
import com.fasterxml.jackson.databind.JsonNode;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.EmbeddingStore;
import io.qdrant.client.QdrantClient;
import org.springframework.core.env.Environment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.CHUNK_INDEX;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.DOCUMENT_ID;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.DOCUMENT_VERSION_ID;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.END_CHAR;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.PAGE_NUMBER;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.START_CHAR;
import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;

// Các bean THẬT của ứng dụng và tiện ích dùng chung cho các evaluator.
public record EvalContext(
        EvalSettings settings,
        Corpus corpus,
        Environment environment,
        ChatModel chatModel,
        EmbeddingModel embeddingModel,
        EmbeddingStore<TextSegment> embeddingStore,
        QdrantClient qdrantClient,
        QdrantProperties qdrantProperties,
        VectorStoreMapper vectorStoreMapper,
        EmbeddingHelper embeddingHelper,
        LLMHelper llmHelper,
        PromptBuilderService promptBuilderService,
        IntentClassifier intentClassifier,
        QuestionRewriter questionRewriter,
        DocumentQAAssistant documentQAAssistant,
        ConversationMemoryHelper memoryHelper,
        EvalConversationMemoryService memoryService,
        GenerationHelper generationHelper,
        EmailGenerationHandler emailHandler,
        FormGenerationHandler formHandler,
        TextExtractionService extractionService,
        ChunkingService chunkingService
) {

    public String chatModelName() {
        return environment.getProperty("gemini.llm-model.model-name");
    }

    public int effectiveTopK() {
        return environment.getProperty("ai.document-qa.top-k", Integer.class, 5);
    }

    public double effectiveThreshold() {
        // QdrantProperties lưu ngưỡng kiểu Float (0.65f = 0.6499999...); làm tròn để ghi kết quả dễ đọc.
        return Math.round(qdrantProperties.getScoreThreshold() * 10_000) / 10_000.0;
    }

    public List<Long> versionIdsOf(JsonNode docIds) {
        List<Long> ids = new ArrayList<>();
        for (JsonNode docId : docIds) {
            ids.add(corpus.require(docId.asText()).numericId());
        }
        return ids;
    }

    // Truy xuất bằng đúng EmbeddingStoreContentRetriever + bộ lọc documentVersionId như DocumentQAConfig,
    // nhưng lấy `depth` kết quả và KHÔNG áp ngưỡng điểm, để Python tính lại Top-K / ngưỡng khác nhau
    // trên cùng một danh sách xếp hạng (cắt bớt danh sách = chạy lại với K nhỏ hơn / ngưỡng cao hơn).
    public List<Map<String, Object>> retrieve(String query, List<Long> versionIds, int depth) {
        if (versionIds.isEmpty()) {
            return List.of();
        }
        EmbeddingStoreContentRetriever retriever = EmbeddingStoreContentRetriever.builder()
                .embeddingStore(embeddingStore)
                .embeddingModel(embeddingModel)
                .maxResults(depth)
                .minScore(0.0)
                .filter(metadataKey(DOCUMENT_VERSION_ID).isIn(versionIds))
                .build();
        List<Content> contents = retriever.retrieve(Query.from(query));
        List<Map<String, Object>> hits = new ArrayList<>();
        for (int i = 0; i < contents.size(); i++) {
            hits.add(hit(contents.get(i), i + 1));
        }
        return hits;
    }

    public Map<String, Object> hit(Content content, int rank) {
        var metadata = content.textSegment().metadata();
        Map<String, Object> hit = new LinkedHashMap<>();
        hit.put("rank", rank);
        Long numericDocId = metadata.getLong(DOCUMENT_ID);
        hit.put("doc_id", corpus.docIdOf(numericDocId));
        hit.put("page", metadata.getInteger(PAGE_NUMBER));
        hit.put("chunk_index", metadata.getInteger(CHUNK_INDEX));
        hit.put("start_char", metadata.getInteger(START_CHAR));
        hit.put("end_char", metadata.getInteger(END_CHAR));
        hit.put("cosine", vectorStoreMapper.cosineScore(content));
        hit.put("text", content.textSegment().text());
        return hit;
    }
}
