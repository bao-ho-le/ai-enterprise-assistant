package com.enterprise.aiassistant.backend.eval.support;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

// Đọc/ghi JSONL (UTF-8, mỗi dòng một object) và tiện ích hash dùng cho metadata.
public final class EvalIo {

    public static final ObjectMapper JSON = new ObjectMapper()
            .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);

    private EvalIo() {
    }

    public static List<ObjectNode> readJsonl(Path file) {
        if (!Files.exists(file)) {
            throw new IllegalArgumentException("Dataset file not found: " + file);
        }
        List<ObjectNode> rows = new ArrayList<>();
        try {
            int lineNo = 0;
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                lineNo++;
                String trimmed = line.strip();
                if (trimmed.isEmpty() || trimmed.startsWith("//")) {
                    continue;
                }
                try {
                    rows.add((ObjectNode) JSON.readTree(trimmed));
                } catch (IOException e) {
                    throw new IllegalArgumentException("Invalid JSON at " + file + ":" + lineNo + ": " + e.getMessage(), e);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return rows;
    }

    public static JsonNode readJson(Path file) {
        try {
            return JSON.readTree(file.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void writeJson(Path file, Object value) {
        try {
            Files.createDirectories(file.getParent());
            JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Ghi nối (append) để một lượt chạy bị ngắt vẫn giữ được các case đã xong; synchronized vì
    // evaluator pipeline có thể chạy song song.
    public static synchronized void appendJsonl(Path file, Map<String, Object> row) {
        try {
            Files.createDirectories(file.getParent());
            try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                writer.write(replaceLoneSurrogates(JSON.writeValueAsString(row)));
                writer.newLine();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // case_id đã chạy THÀNH CÔNG trong file kết quả (để chạy tiếp, không gọi API lại).
    public static Set<String> completedCaseIds(Path file) {
        Set<String> ids = new HashSet<>();
        if (!Files.exists(file)) {
            return ids;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                Map<String, Object> row = JSON.readValue(line, new TypeReference<>() {
                });
                if ("success".equals(row.get("status"))) {
                    ids.add(String.valueOf(row.get("case_id")));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return ids;
    }

    // SlidingWindowSplitter cắt theo vị trí ký tự nên có thể tách đôi cặp surrogate (emoji, ký tự ngoài BMP);
    // thay nửa cặp lẻ bằng U+FFFD để ghi được UTF-8 (chỉ ảnh hưởng file kết quả, không đổi dữ liệu gửi model).
    public static String replaceLoneSurrogates(String text) {
        StringBuilder out = null;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            boolean lone = (Character.isHighSurrogate(ch) && (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))))
                    || (Character.isLowSurrogate(ch) && (i == 0 || !Character.isHighSurrogate(text.charAt(i - 1))));
            if (lone && out == null) {
                out = new StringBuilder(text.substring(0, i));
            }
            if (out != null) {
                out.append(lone ? '�' : ch);
            }
        }
        return out == null ? text : out.toString();
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256(Path file) {
        try {
            return sha256(Files.readAllBytes(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
