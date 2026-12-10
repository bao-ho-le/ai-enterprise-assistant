package com.enterprise.aiassistant.backend.eval.support;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

// Cấu hình một lượt chạy đánh giá, đọc từ system property eval.* (Maven profile "eval" chuyển tiếp các
// property -Deval.xxx sang JVM chạy test). Giá trị rỗng coi như không đặt.
public record EvalSettings(
        List<String> components,
        String datasetVersion,
        String corpusVersion,
        String mode,
        int limit,
        Set<String> ids,
        String experimentId,
        boolean force,
        Path evalRoot,
        Integer topK,
        Double threshold,
        int chunkSize,
        String collection,
        int retrievalDepth,
        boolean qaRewrite,
        int concurrency,
        int maxConsecutiveErrors,
        long minIntervalMs,
        int rpm,
        int maxRetries
) {

    public static final int DEFAULT_CHUNK_SIZE = 1000;

    public static String prop(String name) {
        String value = System.getProperty(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static int intProp(String name, int fallback) {
        String value = prop(name);
        return value == null ? fallback : Integer.parseInt(value);
    }

    public static int chunkSizeFromProperties() {
        return intProp("eval.chunkSize", DEFAULT_CHUNK_SIZE);
    }

    public static String collectionFromProperties() {
        String value = prop("eval.collection");
        return value != null ? value : "eval_c" + chunkSizeFromProperties();
    }

    public static EvalSettings fromSystemProperties() {
        String components = prop("eval.component");
        if (components == null) {
            throw new IllegalArgumentException("Missing -Deval.component (index|extract|intent|rewrite|retrieval|qa|generation|pipeline)");
        }
        String mode = prop("eval.mode") == null ? "smoke" : prop("eval.mode");
        if (!Set.of("smoke", "full").contains(mode)) {
            throw new IllegalArgumentException("eval.mode must be smoke or full");
        }
        String experiment = prop("eval.experiment") != null
                ? prop("eval.experiment")
                : "adhoc-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        if (!experiment.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException("eval.experiment may only contain letters, digits, '.', '_' or '-'");
        }
        String root = prop("eval.root") != null ? prop("eval.root") : Path.of(System.getProperty("user.dir"), "eval").toString();
        String ids = prop("eval.ids");
        return new EvalSettings(
                Arrays.stream(components.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList(),
                prop("eval.dataset") == null ? "v1" : prop("eval.dataset"),
                prop("eval.corpus") == null ? "v1" : prop("eval.corpus"),
                mode,
                intProp("eval.limit", 0),
                ids == null ? Set.of() : Arrays.stream(ids.split(",")).map(String::trim).collect(Collectors.toSet()),
                experiment,
                Boolean.parseBoolean(prop("eval.force")),
                Path.of(root).toAbsolutePath().normalize(),
                prop("eval.topK") == null ? null : Integer.parseInt(prop("eval.topK")),
                prop("eval.threshold") == null ? null : Double.parseDouble(prop("eval.threshold")),
                chunkSizeFromProperties(),
                collectionFromProperties(),
                intProp("eval.retrievalDepth", 10),
                Boolean.parseBoolean(prop("eval.qaRewrite")),
                intProp("eval.concurrency", 1),
                intProp("eval.maxConsecutiveErrors", 3),
                intProp("eval.minIntervalMs", 0),
                intProp("eval.rpm", 0),
                intProp("eval.maxRetries", 3)
        );
    }

    public Path datasetDir() {
        return evalRoot.resolve("datasets").resolve(datasetVersion);
    }

    public Path corpusDir() {
        return evalRoot.resolve("corpus").resolve(corpusVersion);
    }

    public Path experimentDir() {
        return evalRoot.resolve("results").resolve(experimentId);
    }

    public Map<String, Object> asMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("components", components);
        map.put("dataset_version", datasetVersion);
        map.put("corpus_version", corpusVersion);
        map.put("mode", mode);
        map.put("limit", limit);
        map.put("ids", ids);
        map.put("experiment_id", experimentId);
        map.put("force", force);
        map.put("top_k_override", topK);
        map.put("threshold_override", threshold);
        map.put("chunk_size", chunkSize);
        map.put("collection", collection);
        map.put("retrieval_depth", retrievalDepth);
        map.put("qa_rewrite", qaRewrite);
        map.put("concurrency", concurrency);
        map.put("max_consecutive_errors", maxConsecutiveErrors);
        map.put("min_interval_ms", minIntervalMs);
        map.put("rpm", rpm);
        map.put("max_retries", maxRetries);
        return map;
    }
}
