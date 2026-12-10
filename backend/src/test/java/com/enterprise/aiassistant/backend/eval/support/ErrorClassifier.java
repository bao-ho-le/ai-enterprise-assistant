package com.enterprise.aiassistant.backend.eval.support;

import java.util.Locale;

// Phân loại lỗi của một test case để báo cáo tách riêng: rate_limited (quota/429), timeout, failed.
public final class ErrorClassifier {

    private ErrorClassifier() {
    }

    public static String classify(String message) {
        if (message == null) {
            return "failed";
        }
        String m = message.toLowerCase(Locale.ROOT);
        if (m.contains("429") || m.contains("resource_exhausted") || m.contains("quota") || m.contains("rate limit")
                || m.contains("too many requests")) {
            return "rate_limited";
        }
        if (m.contains("timeout") || m.contains("timed out") || m.contains("deadline")) {
            return "timeout";
        }
        if (m.contains("503") || m.contains("unavailable") || m.contains("high demand") || m.contains("overloaded")) {
            return "unavailable";
        }
        return "failed";
    }

    public static boolean isTransient(String status) {
        return "rate_limited".equals(status) || "unavailable".equals(status);
    }

    // Gemini trả "Please retry in 38.33s" khi vượt quota theo phút; dùng làm thời gian chờ nếu có.
    public static long suggestedRetryMillis(String message) {
        if (message == null) {
            return -1;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("retry in ([0-9.]+)s").matcher(message);
        return matcher.find() ? (long) (Double.parseDouble(matcher.group(1)) * 1000) + 1000 : -1;
    }

    public static String describe(Throwable error) {
        StringBuilder text = new StringBuilder();
        Throwable current = error;
        int depth = 0;
        while (current != null && depth < 6) {
            if (!text.isEmpty()) {
                text.append(" <- ");
            }
            text.append(current.getClass().getSimpleName()).append(": ").append(current.getMessage());
            current = current.getCause();
            depth++;
        }
        String result = redact(text.toString());
        return result.length() > 1500 ? result.substring(0, 1500) : result;
    }

    // Che API key (dạng AIza... của Google, hoặc tham số key= trong URL) nếu lỡ xuất hiện trong thông báo lỗi.
    public static String redact(String message) {
        if (message == null) {
            return null;
        }
        return message
                .replaceAll("AIza[0-9A-Za-z_\\-]{20,}", "[REDACTED]")
                .replaceAll("(?i)(key=)[^&\\s\"]+", "$1[REDACTED]");
    }
}
