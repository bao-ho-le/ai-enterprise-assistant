package com.enterprise.aiassistant.backend.eval.support;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

// Khung chạy chung cho mọi evaluator:
//  - lọc case (smoke/full, ids, limit);
//  - bỏ qua case đã thành công trong file kết quả (chạy tiếp được, không gọi API lại trừ khi eval.force=true);
//  - giãn cách giữa các case theo hạn mức Gemini (eval.rpm hoặc eval.minIntervalMs) — việc chờ diễn ra
//    TRƯỚC khi bắt đầu đo nên không làm sai số liệu độ trễ;
//  - thử lại case khi lỗi tạm thời (429 quota, 503 quá tải), tối đa eval.maxRetries lần, chờ theo gợi ý
//    "retry in Ns" của Gemini; mỗi lần thử ghi một dòng (attempt) để báo cáo tỉ lệ lỗi trung thực;
//  - dừng sớm khi lỗi tạm thời lặp lại liên tiếp eval.maxConsecutiveErrors case.
public final class CaseRunner {

    // Không chờ quá lâu cho một lần thử lại (quota theo ngày sẽ có gợi ý chờ rất dài -> dừng hẳn).
    private static final long MAX_RETRY_WAIT_MS = 90_000;

    public interface CaseBody {
        // Trả về các trường output của case; ném exception nếu case lỗi.
        Map<String, Object> run(ObjectNode testCase, CaseCapture capture) throws Exception;
    }

    public record Summary(String component, int selected, int skippedCompleted, int success, int failed,
                          int attempts, double wallSeconds, double throughputPerSecond, boolean abortedOnErrors,
                          long caseIntervalMs) {
        public Map<String, Object> asMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("component", component);
            map.put("selected_cases", selected);
            map.put("skipped_already_completed", skippedCompleted);
            map.put("success", success);
            map.put("failed", failed);
            map.put("attempts", attempts);
            map.put("wall_seconds", wallSeconds);
            map.put("throughput_cases_per_second", throughputPerSecond);
            map.put("aborted_on_consecutive_errors", abortedOnErrors);
            map.put("case_interval_ms", caseIntervalMs);
            return map;
        }
    }

    private final EvalSettings settings;

    public CaseRunner(EvalSettings settings) {
        this.settings = settings;
    }

    public List<ObjectNode> select(List<ObjectNode> cases) {
        List<ObjectNode> selected = new ArrayList<>();
        for (ObjectNode testCase : cases) {
            String id = testCase.path("id").asText();
            if (!settings.ids().isEmpty() && !settings.ids().contains(id)) {
                continue;
            }
            if (settings.ids().isEmpty() && "smoke".equals(settings.mode()) && !testCase.path("smoke").asBoolean(false)) {
                continue;
            }
            selected.add(testCase);
            if (settings.limit() > 0 && selected.size() >= settings.limit()) {
                break;
            }
        }
        return selected;
    }

    // llmCallsPerCase: số lượt gọi Gemini chat trong một case, để đổi eval.rpm thành khoảng cách giữa case.
    public Summary run(String component, List<ObjectNode> allCases, Path outFile, Map<String, Object> runContext,
                       int llmCallsPerCase, CaseBody body) {
        List<ObjectNode> selected = select(allCases);
        Set<String> done = settings.force() ? Set.of() : EvalIo.completedCaseIds(outFile);
        List<ObjectNode> todo = selected.stream().filter(c -> !done.contains(c.path("id").asText())).toList();
        int skipped = selected.size() - todo.size();
        long interval = Math.max(settings.minIntervalMs(),
                settings.rpm() > 0 && llmCallsPerCase > 0 ? (long) Math.ceil(60_000.0 / settings.rpm() * llmCallsPerCase) : 0);
        System.out.printf("[eval] %s: %d selected, %d already completed (skipped), %d to run, %d ms between cases -> %s%n",
                component, selected.size(), skipped, todo.size(), interval, outFile);

        AtomicInteger success = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger consecutiveTransient = new AtomicInteger();
        AtomicLong lastStart = new AtomicLong(0);
        AtomicBoolean aborted = new AtomicBoolean(false);

        java.util.function.Consumer<ObjectNode> task = testCase -> {
            for (int attempt = 1; attempt <= settings.maxRetries() + 1 && !aborted.get(); attempt++) {
                pace(lastStart, interval);
                attempts.incrementAndGet();
                Map<String, Object> row = runOnce(component, testCase, body, runContext, attempt);
                String status = (String) row.get("status");
                boolean transientError = ErrorClassifier.isTransient(status);
                boolean lastAttempt = attempt == settings.maxRetries() + 1;
                long wait = transientError ? retryWait(row, attempt) : -1;
                boolean willRetry = transientError && !lastAttempt && wait >= 0;
                row.put("final_attempt", !willRetry);
                EvalIo.appendJsonl(outFile, row);
                if ("success".equals(status)) {
                    success.incrementAndGet();
                    consecutiveTransient.set(0);
                    return;
                }
                if (!willRetry) {
                    failed.incrementAndGet();
                    if (transientError && consecutiveTransient.incrementAndGet() >= settings.maxConsecutiveErrors()) {
                        aborted.set(true);
                        System.err.printf("[eval] Stopping %s: %d consecutive cases failed with quota/availability "
                                + "errors. Check the Gemini quota, then re-run the same command to resume "
                                + "(completed cases are skipped).%n", component, consecutiveTransient.get());
                    } else if (!transientError) {
                        consecutiveTransient.set(0);
                    }
                    return;
                }
                System.out.printf("[eval] %s %s: %s on attempt %d, retrying in %d ms%n", component,
                        row.get("case_id"), status, attempt, wait);
                sleep(wait);
            }
        };

        long wallStart = System.nanoTime();
        if (settings.concurrency() <= 1) {
            for (ObjectNode testCase : todo) {
                if (aborted.get()) {
                    break;
                }
                task.accept(testCase);
            }
        } else {
            ExecutorService pool = Executors.newFixedThreadPool(settings.concurrency());
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (ObjectNode testCase : todo) {
                    futures.add(pool.submit(() -> {
                        if (!aborted.get()) {
                            task.accept(testCase);
                        }
                    }));
                }
                for (Future<?> future : futures) {
                    future.get();
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                pool.shutdownNow();
            }
        }
        double wall = (System.nanoTime() - wallStart) / 1e9;
        int completed = success.get() + failed.get();
        Summary summary = new Summary(component, selected.size(), skipped, success.get(), failed.get(), attempts.get(),
                wall, wall > 0 ? completed / wall : 0, aborted.get(), interval);
        System.out.printf("[eval] %s finished: %d success, %d failed (%d attempts) in %.1fs%n", component,
                success.get(), failed.get(), attempts.get(), wall);
        return summary;
    }

    private Map<String, Object> runOnce(String component, ObjectNode testCase, CaseBody body,
                                        Map<String, Object> runContext, int attempt) {
        CaseCapture capture = CaseCapture.begin();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("experiment_id", settings.experimentId());
        row.put("component", component);
        row.put("case_id", testCase.path("id").asText());
        row.put("attempt", attempt);
        row.put("started_at", Instant.now().toString());
        long start = System.nanoTime();
        try {
            Map<String, Object> output = body.run(testCase, capture);
            row.putAll(output);
            row.put("status", output.getOrDefault("status", "success"));
        } catch (Throwable error) {
            String message = ErrorClassifier.describe(error);
            String usageError = capture.firstFailedCallError();
            row.put("status", ErrorClassifier.classify(message + " " + usageError));
            row.put("error", message + (usageError == null ? "" : " | model error: " + usageError));
        } finally {
            row.put("latency_ms_total", (System.nanoTime() - start) / 1_000_000.0);
            row.put("timings_ms", capture.timingsMs());
            row.put("stage_call_counts", capture.stageCounts());
            row.put("usage", capture.usageSummary());
            row.putAll(runContext);
            CaseCapture.end();
        }
        return row;
    }

    private long retryWait(Map<String, Object> row, int attempt) {
        long suggested = ErrorClassifier.suggestedRetryMillis(String.valueOf(row.get("error")));
        if (suggested > MAX_RETRY_WAIT_MS) {
            return -1;   // có thể là quota theo ngày: không chờ
        }
        return suggested > 0 ? suggested : Math.min(MAX_RETRY_WAIT_MS, 5_000L * (1L << (attempt - 1)));
    }

    private void pace(AtomicLong lastStart, long intervalMs) {
        if (intervalMs <= 0) {
            return;
        }
        synchronized (lastStart) {
            long waitNanos = lastStart.get() + intervalMs * 1_000_000L - System.nanoTime();
            if (lastStart.get() != 0 && waitNanos > 0) {
                sleep(waitNanos / 1_000_000L);
            }
            lastStart.set(System.nanoTime());
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(Math.max(0, millis));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
