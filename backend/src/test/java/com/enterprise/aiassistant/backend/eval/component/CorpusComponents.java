package com.enterprise.aiassistant.backend.eval.component;

import com.enterprise.aiassistant.backend.ai.analytics.usage.enums.ConversationType;
import com.enterprise.aiassistant.backend.ai.analytics.usage.listener.AIUsageContext;
import com.enterprise.aiassistant.backend.eval.support.CaseCapture;
import com.enterprise.aiassistant.backend.eval.support.Corpus;
import com.enterprise.aiassistant.backend.eval.support.EvalIo;
import com.enterprise.aiassistant.backend.processing.chunking.support.SlidingWindowSplitter;
import com.enterprise.aiassistant.backend.processing.extraction.dto.ExtractedText;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.util.concurrent.Futures;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import io.qdrant.client.grpc.Collections;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.CHUNK_ID;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.CHUNK_INDEX;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.DOCUMENT_ID;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.DOCUMENT_VERSION_ID;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.EMBEDDING_MODEL;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.PAGE_NUMBER;

// Thành phần làm việc với bộ tài liệu đánh giá:
//  - extract: trích xuất + chia chunk bằng code thật của ứng dụng, ghi ra file text để người gán nhãn
//    đọc và để Python kiểm tra trích dẫn (evidence quote) trong dataset. Không gọi API.
//  - index: tạo collection Qdrant riêng cho đánh giá (mặc định eval_c<chunkSize>), embedding bằng Gemini
//    thật và ghi point với payload giống hệt luồng xử lý tài liệu của ứng dụng.
public final class CorpusComponents {

    // Cùng kích thước lô với DocumentProcessingService.EMBEDDING_BATCH_SIZE.
    private static final int EMBEDDING_BATCH_SIZE = 100;
    // chunkId = numericDocId * CHUNK_ID_STRIDE + chunkIndex (ổn định giữa các lần index cùng cấu hình).
    private static final long CHUNK_ID_STRIDE = 100_000L;

    private CorpusComponents() {
    }

    public static Map<String, List<TextSegment>> chunkAll(EvalContext ctx) {
        Map<String, List<TextSegment>> result = new LinkedHashMap<>();
        for (Corpus.Doc doc : ctx.corpus().documents()) {
            ExtractedText extracted = ctx.corpus().extract(doc, ctx.extractionService());
            result.put(doc.docId(), ctx.chunkingService().chunk(extracted, doc.extension()));
        }
        return result;
    }

    public static Map<String, Object> extract(EvalContext ctx) {
        ctx.corpus().verify();
        Path outDir = ctx.corpus().dir().resolve("extracted");
        Map<String, Object> summary = new LinkedHashMap<>();
        Map<String, List<TextSegment>> chunks = chunkAll(ctx);
        try {
            Files.createDirectories(outDir);
            for (Corpus.Doc doc : ctx.corpus().documents()) {
                ExtractedText extracted = ctx.corpus().extract(doc, ctx.extractionService());
                StringBuilder pages = new StringBuilder();
                List<String> pageList = extracted.getPages() == null ? List.of() : extracted.getPages();
                for (int i = 0; i < pageList.size(); i++) {
                    pages.append("===== PAGE ").append(i + 1).append(" =====\n").append(pageList.get(i)).append("\n\n");
                }
                if (pageList.isEmpty()) {
                    pages.append("===== PAGE 1 =====\n").append(extracted.getContent()).append('\n');
                }
                Files.writeString(outDir.resolve(doc.docId() + ".pages.txt"), pages, StandardCharsets.UTF_8);

                Path chunkFile = outDir.resolve(doc.docId() + ".chunks.c" + ctx.settings().chunkSize() + ".jsonl");
                Files.deleteIfExists(chunkFile);
                for (TextSegment segment : chunks.get(doc.docId())) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("doc_id", doc.docId());
                    row.put("chunk_index", segment.metadata().getInteger(CHUNK_INDEX));
                    row.put("page", segment.metadata().getInteger(PAGE_NUMBER));
                    row.put("chars", segment.text().length());
                    row.put("text", segment.text());
                    EvalIo.appendJsonl(chunkFile, row);
                }
                summary.put(doc.docId(), Map.of(
                        "pages", pageList.size(),
                        "characters", extracted.getContent() == null ? 0 : extracted.getContent().length(),
                        "chunks", chunks.get(doc.docId()).size()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.out.println("[eval] extracted corpus to " + outDir + ": " + summary);
        return summary;
    }

    public static Map<String, Object> index(EvalContext ctx) {
        String collection = ctx.qdrantProperties().getCollectionName();
        if (!collection.startsWith("eval_")) {
            throw new IllegalStateException("Refusing to index into '" + collection + "': evaluation collections must "
                    + "start with 'eval_' so the application's own collection is never touched.");
        }
        String fingerprint = ctx.corpus().fingerprint();
        String embeddingModel = ctx.embeddingHelper().getModelName();
        Path manifestFile = ctx.settings().evalRoot().resolve("results").resolve("index").resolve(collection + ".json");

        boolean exists = Futures.getUnchecked(ctx.qdrantClient().collectionExistsAsync(collection));
        if (exists && Files.exists(manifestFile) && !ctx.settings().force()) {
            JsonNode previous = EvalIo.readJson(manifestFile);
            boolean same = fingerprint.equals(previous.path("corpus_fingerprint").asText())
                    && SlidingWindowSplitter.CHUNK_SIZE == previous.path("chunk_size").asInt()
                    && embeddingModel.equals(previous.path("embedding_model").asText());
            if (same) {
                System.out.println("[eval] collection " + collection + " already indexed with the same corpus, chunk size "
                        + "and embedding model; skipping (use -Deval.force=true to rebuild).");
                return Map.of("collection", collection, "skipped", true);
            }
            throw new IllegalStateException("Collection " + collection + " exists but was built from a different corpus/"
                    + "chunk size/embedding model. Re-run with -Deval.force=true to rebuild it.");
        }
        if (exists) {
            Futures.getUnchecked(ctx.qdrantClient().deleteCollectionAsync(collection));
        }
        Futures.getUnchecked(ctx.qdrantClient().createCollectionAsync(collection,
                Collections.VectorParams.newBuilder()
                        .setSize(ctx.qdrantProperties().getVectorSize())
                        .setDistance(Collections.Distance.Cosine)
                        .build()));

        Map<String, List<TextSegment>> chunks = chunkAll(ctx);
        List<TextSegment> all = new ArrayList<>();
        for (Corpus.Doc doc : ctx.corpus().documents()) {
            for (TextSegment segment : chunks.get(doc.docId())) {
                long chunkId = doc.numericId() * CHUNK_ID_STRIDE + segment.metadata().getInteger(CHUNK_INDEX);
                segment.metadata()
                        .put(CHUNK_ID, chunkId)
                        .put(DOCUMENT_ID, doc.numericId())
                        .put(DOCUMENT_VERSION_ID, doc.numericId())
                        .put(EMBEDDING_MODEL, embeddingModel)
                        .put("evalDocId", doc.docId());
                all.add(segment);
            }
        }

        // Gói Free Tier giới hạn token embedding theo phút (đã gặp: 30.000 token/phút cho gemini-embedding-001).
        // eval.embedTpm > 0 thì chia lô nhỏ hơn và giãn cách để không vượt hạn mức; nội dung từng đoạn và
        // embedding không đổi, chỉ đổi cách gom lô gửi đi.
        int tpm = Integer.getInteger("eval.embedTpm", 0);
        java.util.ArrayDeque<long[]> window = new java.util.ArrayDeque<>();
        CaseCapture capture = CaseCapture.begin();
        long start = System.nanoTime();
        try (AIUsageContext ignored = AIUsageContext.open(ConversationType.DOCUMENT_INDEXING, null, null)) {
            List<Embedding> embeddings = new ArrayList<>();
            for (List<TextSegment> batch : batches(all, tpm)) {
                embeddings.addAll(embedWithBudget(ctx, batch, tpm, window));
            }
            ctx.embeddingStore().addAll(
                    all.stream().map(ctx.vectorStoreMapper()::pointId).toList(),
                    embeddings,
                    all);
        } finally {
            CaseCapture.end();
        }

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("collection", collection);
        manifest.put("corpus_version", ctx.corpus().version());
        manifest.put("corpus_fingerprint", fingerprint);
        manifest.put("chunk_size", SlidingWindowSplitter.CHUNK_SIZE);
        manifest.put("overlap", SlidingWindowSplitter.OVERLAP_SIZE);
        manifest.put("embedding_model", embeddingModel);
        manifest.put("vector_size", ctx.qdrantProperties().getVectorSize());
        manifest.put("points", all.size());
        Map<String, Integer> perDoc = new LinkedHashMap<>();
        chunks.forEach((docId, list) -> perDoc.put(docId, list.size()));
        manifest.put("chunks_per_document", perDoc);
        manifest.put("embedding_tokens_per_minute_budget", tpm);
        manifest.put("indexed_at", Instant.now().toString());
        manifest.put("indexing_seconds", (System.nanoTime() - start) / 1e9);
        manifest.put("timings_ms", capture.timingsMs());
        manifest.put("usage", capture.usageSummary());
        EvalIo.writeJson(manifestFile, manifest);
        System.out.println("[eval] indexed " + all.size() + " chunks into " + collection);
        return manifest;
    }

    // Ước lượng bảo thủ số token Gemini của một đoạn (tiếng Việt thường ~3 ký tự/token): ký tự / 2.5.
    private static long estimateTokens(TextSegment segment) {
        return (long) Math.ceil(segment.text().length() / 2.5);
    }

    private static List<List<TextSegment>> batches(List<TextSegment> all, int tpm) {
        List<List<TextSegment>> out = new ArrayList<>();
        List<TextSegment> current = new ArrayList<>();
        long tokens = 0;
        long cap = tpm > 0 ? tpm / 2 : Long.MAX_VALUE;   // mỗi lô tối đa nửa hạn mức phút
        for (TextSegment segment : all) {
            long t = estimateTokens(segment);
            if (!current.isEmpty() && (current.size() >= EMBEDDING_BATCH_SIZE || tokens + t > cap)) {
                out.add(current);
                current = new ArrayList<>();
                tokens = 0;
            }
            current.add(segment);
            tokens += t;
        }
        if (!current.isEmpty()) {
            out.add(current);
        }
        return out;
    }

    // Chờ cho tới khi tổng token đã gửi trong 60 giây gần nhất + lô này không vượt tpm; lỗi 429 thì chờ theo
    // gợi ý "retry in Ns" của Gemini rồi gửi lại (tối đa 5 lần).
    private static List<Embedding> embedWithBudget(EvalContext ctx, List<TextSegment> batch, int tpm,
                                                   java.util.ArrayDeque<long[]> window) {
        long tokens = batch.stream().mapToLong(CorpusComponents::estimateTokens).sum();
        for (int attempt = 1; ; attempt++) {
            if (tpm > 0) {
                while (true) {
                    long now = System.currentTimeMillis();
                    while (!window.isEmpty() && now - window.peekFirst()[0] > 60_000) {
                        window.pollFirst();
                    }
                    long used = window.stream().mapToLong(w -> w[1]).sum();
                    if (used + tokens <= tpm || window.isEmpty()) {
                        break;
                    }
                    sleep(60_000 - (now - window.peekFirst()[0]) + 500);
                }
                window.addLast(new long[]{System.currentTimeMillis(), tokens});
            }
            try {
                return ctx.embeddingModel().embedAll(batch).content();
            } catch (RuntimeException e) {
                String message = String.valueOf(e.getMessage());
                long wait = com.enterprise.aiassistant.backend.eval.support.ErrorClassifier.suggestedRetryMillis(message);
                boolean rateLimited = "rate_limited".equals(
                        com.enterprise.aiassistant.backend.eval.support.ErrorClassifier.classify(message))
                        || e.getClass().getSimpleName().contains("RateLimit");
                if (!rateLimited || attempt >= 5) {
                    throw e;
                }
                System.out.printf("[eval] embedding batch of %d segments rate-limited, waiting %d ms (attempt %d)%n",
                        batch.size(), wait > 0 ? wait : 60_000, attempt);
                sleep(wait > 0 ? wait : 60_000);
            }
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(Math.max(0, millis));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
