package com.enterprise.aiassistant.backend.support;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;

import java.util.List;

/**
 * Deterministic, offline LangChain4j {@link EmbeddingModel} used by integration tests.
 *
 * <p>Same text always produces the same vector, so vector similarity assertions are stable.
 * No network access, no API key, no quota.
 */
public class DeterministicEmbeddingModel implements EmbeddingModel {

    public static final String MODEL_NAME = "deterministic-test-embedding";

    private final int dimension;

    public DeterministicEmbeddingModel(int dimension) {

        if (dimension <= 0) {
            throw new IllegalArgumentException("dimension must be positive");
        }

        this.dimension = dimension;
    }

    // Mọi cách gọi khác (embed(String), embed(TextSegment), doEmbed) đều dồn về embedAll.
    @Override
    public Response<List<Embedding>> embedAll(List<TextSegment> textSegments) {

        return Response.from(textSegments.stream()
                .map(segment -> Embedding.from(vectorOf(segment.text())))
                .toList());
    }

    @Override
    public int dimension() {
        return dimension;
    }

    @Override
    public String modelName() {
        return MODEL_NAME;
    }

    /**
     * Vector for the given text, computed the same way as {@link #embedAll(List)}
     * (so tests can seed Qdrant and query with the same content).
     */
    public float[] vectorOf(String text) {

        float[] vector = new float[dimension];

        int seed = seedOf(text);

        for (int i = 0; i < dimension; i++) {
            // floorMod keeps every component in [0.01, 1.01] and is never negative.
            vector[i] = 0.01f + (Math.floorMod(seed + (long) i * 2_654_435_761L, 1000) / 1000f);
        }

        return vector;
    }

    private int seedOf(String text) {

        int seed = 7;

        for (int i = 0; i < text.length(); i++) {
            seed = 31 * seed + text.charAt(i);
        }

        return seed;
    }
}
