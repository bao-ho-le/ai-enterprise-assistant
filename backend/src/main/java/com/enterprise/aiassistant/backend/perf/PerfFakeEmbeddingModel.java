package com.enterprise.aiassistant.backend.perf;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.listener.EmbeddingModelListener;
import dev.langchain4j.model.embedding.request.EmbeddingInput;
import dev.langchain4j.model.embedding.request.EmbeddingRequest;
import dev.langchain4j.model.embedding.response.EmbeddingResponse;
import dev.langchain4j.model.output.TokenUsage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Embedding giả cho profile "perf-fake". Không thể trả vector ngẫu nhiên: độ tương đồng với các đoạn
// tài liệu sẽ dưới ngưỡng 0.65 nên Document QA không tìm được đoạn nào và đi luồng khác. Cũng không thể
// gọi Gemini thật mỗi lần vì tăng tải sẽ vượt 100 request/phút của embedding.
// Cách làm: vector thật của từng câu hỏi được lưu vào file cache. Câu nào chưa có thì (nếu cho phép)
// gọi Gemini thật đúng một lần rồi ghi thêm vào file; các lần chạy sau chỉ tra file.
public class PerfFakeEmbeddingModel implements EmbeddingModel {

    static final String MODEL_NAME = "perf-fake-embedding";

    private static final int CHARS_PER_TOKEN = 4;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Map<String, float[]> cache;
    private final Path cacheFile;
    // null khi không cho gọi Gemini để bổ sung cache
    private final EmbeddingModel recorder;
    private final long delayMs;
    private final List<EmbeddingModelListener> listeners;

    public PerfFakeEmbeddingModel(Path cacheFile, EmbeddingModel recorder, long delayMs, EmbeddingModelListener listener) {
        this.cacheFile = cacheFile;
        this.cache = new ConcurrentHashMap<>(load(cacheFile));
        this.recorder = recorder;
        this.delayMs = delayMs;
        this.listeners = List.of(listener);
    }

    @Override
    public EmbeddingResponse doEmbed(EmbeddingRequest request) {

        PerfFakeChatModel.sleep(delayMs);

        List<Embedding> embeddings = new ArrayList<>();
        int tokens = 0;

        for (EmbeddingInput input : request.inputs()) {
            embeddings.add(Embedding.from(vectorOf(input.text())));
            tokens += Math.max(1, input.text().length() / CHARS_PER_TOKEN);
        }

        return EmbeddingResponse.builder()
                .embeddings(embeddings)
                .modelName(MODEL_NAME)
                .tokenUsage(new TokenUsage(tokens, 0))
                .build();
    }

    @Override
    public List<EmbeddingModelListener> listeners() {
        return listeners;
    }

    @Override
    public String modelName() {
        return MODEL_NAME;
    }

    @Override
    public int dimension() {
        return cache.values().stream().findFirst().map(vector -> vector.length)
                .orElseGet(() -> recorder != null ? recorder.dimension() : 0);
    }


    // Helper

    private float[] vectorOf(String text) {

        float[] cached = cache.get(text);
        if (cached != null) {
            return cached;
        }

        if (recorder == null) {
            throw new IllegalStateException("No cached embedding for text (enable perf.fake.record-missing-embeddings): " + text);
        }

        float[] vector = recorder.embed(text).content().vector();
        cache.put(text, vector);
        save();
        return vector;
    }

    private synchronized void save() {
        try {
            Files.createDirectories(cacheFile.toAbsolutePath().getParent());
            JSON.writeValue(cacheFile.toFile(), cache);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write embedding cache " + cacheFile, e);
        }
    }

    private static Map<String, float[]> load(Path file) {

        if (!Files.exists(file)) {
            return Map.of();
        }

        try {
            return JSON.readValue(file.toFile(), new TypeReference<Map<String, float[]>>() {
            });
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read embedding cache " + file, e);
        }
    }
}
