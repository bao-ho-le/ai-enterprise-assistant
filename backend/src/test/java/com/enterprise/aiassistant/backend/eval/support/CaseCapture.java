package com.enterprise.aiassistant.backend.eval.support;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

// Thu thập thời gian từng stage và các lượt gọi model (usage) của MỘT test case trên thread hiện tại.
// Thời gian đo bằng System.nanoTime (đồng hồ đơn điệu, không bị ảnh hưởng khi chỉnh giờ hệ thống).
public final class CaseCapture {

    private static final ThreadLocal<CaseCapture> CURRENT = new ThreadLocal<>();

    // Nhãn gán cho lượt gọi ChatModel đang chạy (intent / rewrite / generation ...), do evaluator đặt.
    private String llmStage = "llm";

    private final Map<String, long[]> stageNanos = new LinkedHashMap<>();   // stage -> {tổng nanos, số lần}
    private final List<Map<String, Object>> usage = new ArrayList<>();

    public static CaseCapture begin() {
        CaseCapture capture = new CaseCapture();
        CURRENT.set(capture);
        return capture;
    }

    public static CaseCapture current() {
        return CURRENT.get();
    }

    public static void end() {
        CURRENT.remove();
    }

    public static void record(String stage, long nanos) {
        CaseCapture capture = CURRENT.get();
        if (capture == null) {
            return;
        }
        String key = "llm".equals(stage) ? capture.llmStage : stage;
        capture.stageNanos.computeIfAbsent(key, k -> new long[2]);
        capture.stageNanos.get(key)[0] += nanos;
        capture.stageNanos.get(key)[1] += 1;
    }

    public static String llmStage() {
        CaseCapture capture = CURRENT.get();
        return capture == null ? "llm" : capture.llmStage;
    }

    // Chạy supplier với nhãn stage cho các lượt gọi ChatModel bên trong, đồng thời đo tổng thời gian
    // của cả bước (gồm cả phần xử lý ngoài model) dưới tên stepName.
    public <T> T step(String stepName, String llmStageName, Supplier<T> body) {
        String previous = llmStage;
        llmStage = llmStageName;
        long start = System.nanoTime();
        try {
            return body.get();
        } finally {
            long elapsed = System.nanoTime() - start;
            stageNanos.computeIfAbsent("step:" + stepName, k -> new long[2]);
            stageNanos.get("step:" + stepName)[0] += elapsed;
            stageNanos.get("step:" + stepName)[1] += 1;
            llmStage = previous;
        }
    }

    public void addUsage(Map<String, Object> call) {
        usage.add(call);
    }

    public List<Map<String, Object>> usage() {
        return usage;
    }

    public boolean hasFailedCall() {
        return usage.stream().anyMatch(call -> "FAILED".equals(String.valueOf(call.get("status"))));
    }

    public String firstFailedCallError() {
        return usage.stream()
                .filter(call -> "FAILED".equals(String.valueOf(call.get("status"))))
                .map(call -> String.valueOf(call.get("error")))
                .findFirst()
                .orElse(null);
    }

    // Thời gian (ms) theo stage: "embedding", "retrieval", "<llmStage>" đo tại proxy của bean thật,
    // "step:<tên>" đo bao quanh cả một bước của evaluator.
    public Map<String, Object> timingsMs() {
        Map<String, Object> out = new LinkedHashMap<>();
        stageNanos.forEach((stage, value) -> out.put(stage, value[0] / 1_000_000.0));
        return out;
    }

    public Map<String, Object> stageCounts() {
        Map<String, Object> out = new LinkedHashMap<>();
        stageNanos.forEach((stage, value) -> out.put(stage, value[1]));
        return out;
    }

    public Map<String, Object> usageSummary() {
        long input = 0;
        long output = 0;
        Map<String, Map<String, Long>> byModel = new LinkedHashMap<>();
        for (Map<String, Object> call : usage) {
            long in = call.get("input_tokens") == null ? 0 : ((Number) call.get("input_tokens")).longValue();
            long outTok = call.get("output_tokens") == null ? 0 : ((Number) call.get("output_tokens")).longValue();
            input += in;
            output += outTok;
            Map<String, Long> model = byModel.computeIfAbsent(String.valueOf(call.get("model")), k -> new LinkedHashMap<>());
            model.merge("input_tokens", in, Long::sum);
            model.merge("output_tokens", outTok, Long::sum);
            model.merge("calls", 1L, Long::sum);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("input_tokens", input);
        out.put("output_tokens", output);
        out.put("calls", usage.size());
        out.put("by_model", byModel);
        out.put("calls_detail", usage);
        return out;
    }
}
