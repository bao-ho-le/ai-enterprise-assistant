package com.enterprise.aiassistant.backend.eval;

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
import com.enterprise.aiassistant.backend.eval.component.AiComponents;
import com.enterprise.aiassistant.backend.eval.component.CorpusComponents;
import com.enterprise.aiassistant.backend.eval.component.EvalContext;
import com.enterprise.aiassistant.backend.eval.support.CaseRunner;
import com.enterprise.aiassistant.backend.eval.support.Corpus;
import com.enterprise.aiassistant.backend.eval.support.EvalConversationMemoryService;
import com.enterprise.aiassistant.backend.eval.support.EvalIo;
import com.enterprise.aiassistant.backend.eval.support.EvalSettings;
import com.enterprise.aiassistant.backend.processing.chunking.service.ChunkingService;
import com.enterprise.aiassistant.backend.processing.chunking.support.SlidingWindowSplitter;
import com.enterprise.aiassistant.backend.processing.extraction.service.TextExtractionService;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingStore;
import io.qdrant.client.QdrantClient;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Điểm chạy của module đánh giá chất lượng AI (backend/eval). KHÔNG chạy trong vòng đời test thường:
 * tên lớp không khớp mẫu *Test/*IT của Surefire/Failsafe và lớp bị tắt nếu thiếu -Deval.enabled=true
 * (Maven profile "eval" đặt sẵn). Chạy với Gemini và Qdrant THẬT, xem backend/eval/README.md.
 */
@Tag("eval")
@EnabledIfSystemProperty(named = "eval.enabled", matches = "true")
@SpringBootTest(classes = EvalContextConfig.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class AiEvaluationRunner {

    static {
        // SlidingWindowSplitter đọc kích thước chunk lúc nạp lớp, nên phải đặt trước khi Spring khởi tạo bean.
        System.setProperty("chunking.chunk-size", String.valueOf(EvalSettings.chunkSizeFromProperties()));
    }

    @DynamicPropertySource
    static void evalProperties(DynamicPropertyRegistry registry) {
        // Luôn dùng collection riêng cho đánh giá, không bao giờ là collection của ứng dụng.
        registry.add("qdrant.collection-name", EvalSettings::collectionFromProperties);
        if (EvalSettings.prop("eval.threshold") != null) {
            registry.add("qdrant.score-threshold", () -> EvalSettings.prop("eval.threshold"));
        }
        // Model chat dùng cho lượt đánh giá (mặc định: model của ứng dụng). Chỉ ghi đè trong context đánh giá,
        // không đổi application.properties; metadata ghi rõ cả model của ứng dụng lẫn model thực sự được dùng.
        if (EvalSettings.prop("eval.chatModel") != null) {
            registry.add("gemini.llm-model.model-name", () -> EvalSettings.prop("eval.chatModel"));
        }
        if (EvalSettings.prop("eval.topK") != null) {
            registry.add("ai.document-qa.top-k", () -> EvalSettings.prop("eval.topK"));
        }
    }

    @Autowired Environment environment;
    @Autowired ChatModel chatModel;
    @Autowired EmbeddingModel embeddingModel;
    @Autowired EmbeddingStore<TextSegment> embeddingStore;
    @Autowired QdrantClient qdrantClient;
    @Autowired QdrantProperties qdrantProperties;
    @Autowired VectorStoreMapper vectorStoreMapper;
    @Autowired EmbeddingHelper embeddingHelper;
    @Autowired LLMHelper llmHelper;
    @Autowired PromptBuilderService promptBuilderService;
    @Autowired IntentClassifier intentClassifier;
    @Autowired QuestionRewriter questionRewriter;
    @Autowired DocumentQAAssistant documentQAAssistant;
    @Autowired ConversationMemoryHelper memoryHelper;
    @Autowired EvalConversationMemoryService memoryService;
    @Autowired GenerationHelper generationHelper;
    @Autowired EmailGenerationHandler emailHandler;
    @Autowired FormGenerationHandler formHandler;
    @Autowired TextExtractionService extractionService;
    @Autowired ChunkingService chunkingService;

    @Test
    void run() throws Exception {
        EvalSettings settings = EvalSettings.fromSystemProperties();
        if (!qdrantProperties.getCollectionName().startsWith("eval_")) {
            throw new IllegalStateException("Evaluation must use an 'eval_' Qdrant collection");
        }
        Corpus corpus = new Corpus(settings.corpusDir());
        EvalContext ctx = new EvalContext(settings, corpus, environment, chatModel, embeddingModel, embeddingStore,
                qdrantClient, qdrantProperties, vectorStoreMapper, embeddingHelper, llmHelper, promptBuilderService,
                intentClassifier, questionRewriter, documentQAAssistant, memoryHelper, memoryService,
                generationHelper, emailHandler, formHandler, extractionService, chunkingService);

        for (String component : settings.components()) {
            Map<String, Object> metadata = baseMetadata(ctx, component);
            Map<String, Object> result = switch (component) {
                case "extract" -> CorpusComponents.extract(ctx);
                case "index" -> CorpusComponents.index(ctx);
                case "intent" -> runCases(ctx, component, "intent_classification.jsonl", metadata, 1,
                        (c, capture, i) -> AiComponents.intent(ctx, c, capture));
                case "rewrite" -> runCases(ctx, component, "question_rewriting.jsonl", metadata, 1,
                        (c, capture, i) -> AiComponents.rewrite(ctx, c, capture, i));
                case "retrieval" -> runCases(ctx, component, "document_qa.jsonl", metadata, 0,
                        (c, capture, i) -> AiComponents.retrieval(ctx, c, capture));
                case "qa" -> runCases(ctx, component, "document_qa.jsonl", metadata, settings.qaRewrite() ? 2 : 1,
                        (c, capture, i) -> AiComponents.documentQa(ctx, c, capture, i));
                case "generation" -> runCases(ctx, component, "content_generation.jsonl", metadata, 1,
                        (c, capture, i) -> AiComponents.generation(ctx, c, capture));
                case "pipeline" -> runCases(ctx, component, "document_qa.jsonl", metadata, 3,
                        (c, capture, i) -> AiComponents.pipeline(ctx, c, capture, i));
                default -> throw new IllegalArgumentException("Unknown eval.component: " + component);
            };
            metadata.put("result_summary", result);
            metadata.put("finished_at", Instant.now().toString());
            EvalIo.appendJsonl(settings.experimentDir().resolve("runs.jsonl"), metadata);
        }
    }

    interface IndexedBody {
        Map<String, Object> run(ObjectNode testCase, com.enterprise.aiassistant.backend.eval.support.CaseCapture capture,
                                long index) throws Exception;
    }

    private Map<String, Object> runCases(EvalContext ctx, String component, String datasetFile,
                                         Map<String, Object> metadata, int llmCallsPerCase, IndexedBody body) {
        EvalSettings settings = ctx.settings();
        Path dataset = settings.datasetDir().resolve(datasetFile);
        List<ObjectNode> cases = EvalIo.readJsonl(dataset);
        metadata.put("dataset_file", datasetFile);
        metadata.put("dataset_sha256", EvalIo.sha256(dataset));
        if (List.of("retrieval", "qa", "rewrite", "pipeline").contains(component)) {
            ctx.corpus().verify();
            requireIndexed(ctx);
        }
        // Thông tin cấu hình gắn vào từng dòng kết quả, để gộp nhiều lượt chạy vẫn phân biệt được.
        Map<String, Object> runContext = new LinkedHashMap<>();
        runContext.put("dataset_version", settings.datasetVersion());
        runContext.put("chunk_size", SlidingWindowSplitter.CHUNK_SIZE);
        runContext.put("collection", qdrantProperties.getCollectionName());
        runContext.put("chat_model", ctx.chatModelName());
        AtomicLong counter = new AtomicLong();
        CaseRunner.Summary summary = new CaseRunner(settings).run(component, cases,
                settings.experimentDir().resolve(component + ".jsonl"), runContext, llmCallsPerCase,
                (c, capture) -> body.run(c, capture, counter.incrementAndGet()));
        return summary.asMap();
    }

    private void requireIndexed(EvalContext ctx) {
        String collection = qdrantProperties.getCollectionName();
        boolean exists = com.google.common.util.concurrent.Futures.getUnchecked(qdrantClient.collectionExistsAsync(collection));
        if (!exists) {
            throw new IllegalStateException("Qdrant collection " + collection + " does not exist. Run the 'index' "
                    + "component first with the same -Deval.chunkSize.");
        }
    }

    private Map<String, Object> baseMetadata(EvalContext ctx, String component) {
        EvalSettings settings = ctx.settings();
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("experiment_id", settings.experimentId());
        meta.put("component", component);
        meta.put("started_at", Instant.now().toString());
        meta.put("dataset_version", settings.datasetVersion());
        meta.put("corpus_version", ctx.corpus().version());
        meta.put("git", gitInfo(settings.evalRoot()));
        Map<String, Object> models = new LinkedHashMap<>();
        models.put("chat_model", ctx.chatModelName());
        models.put("application_chat_model", applicationChatModel());
        models.put("chat_model_overridden_for_evaluation", EvalSettings.prop("eval.chatModel") != null);
        models.put("chat_temperature", environment.getProperty("gemini.llm-model.temperature"));
        models.put("embedding_model", embeddingHelper.getModelName());
        meta.put("models", models);
        meta.put("prompt_versions", promptVersions());
        Map<String, Object> retrieval = new LinkedHashMap<>();
        retrieval.put("collection", qdrantProperties.getCollectionName());
        retrieval.put("chunk_size", SlidingWindowSplitter.CHUNK_SIZE);
        retrieval.put("chunk_overlap", SlidingWindowSplitter.OVERLAP_SIZE);
        retrieval.put("qa_top_k", ctx.effectiveTopK());
        retrieval.put("score_threshold_cosine", Math.round(ctx.effectiveThreshold() * 10_000) / 10_000.0);
        retrieval.put("retrieval_depth_for_sweeps", settings.retrievalDepth());
        retrieval.put("vector_size", qdrantProperties.getVectorSize());
        retrieval.put("distance", "Cosine");
        meta.put("retrieval", retrieval);
        meta.put("settings", settings.asMap());
        meta.put("java_version", System.getProperty("java.version"));
        return meta;
    }

    // Model chat cấu hình trong application.properties (trước khi bị eval.chatModel ghi đè).
    private String applicationChatModel() {
        for (var source : ((org.springframework.core.env.ConfigurableEnvironment) environment).getPropertySources()) {
            if (source.getName().contains("application.properties")) {
                Object value = source.getProperty("gemini.llm-model.model-name");
                if (value != null) {
                    return environment.resolvePlaceholders(String.valueOf(value));
                }
            }
        }
        return null;
    }

    // "Phiên bản prompt" = SHA-256 (12 ký tự đầu) của từng file prompt đang dùng.
    private Map<String, String> promptVersions() {
        Map<String, String> versions = new TreeMap<>();
        try {
            for (Resource resource : new PathMatchingResourcePatternResolver().getResources("classpath*:prompts/*.txt")) {
                try (var in = resource.getInputStream()) {
                    versions.put(resource.getFilename(), EvalIo.sha256(in.readAllBytes()).substring(0, 12));
                }
            }
        } catch (Exception e) {
            versions.put("error", e.getMessage());
        }
        return versions;
    }

    private Map<String, Object> gitInfo(Path dir) {
        Map<String, Object> git = new LinkedHashMap<>();
        git.put("commit", runGit(dir, "rev-parse", "HEAD"));
        git.put("branch", runGit(dir, "rev-parse", "--abbrev-ref", "HEAD"));
        String status = runGit(dir, "status", "--porcelain", "--", "../src");
        git.put("source_dirty", status != null && !status.isBlank());
        return git;
    }

    private String runGit(Path dir, String... args) {
        try {
            String[] command = new String[args.length + 1];
            command[0] = "git";
            System.arraycopy(args, 0, command, 1, args.length);
            Process process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
            String output;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                output = String.join("\n", reader.lines().toList()).trim();
            }
            return process.waitFor() == 0 ? output : null;
        } catch (Exception e) {
            return null;
        }
    }
}
