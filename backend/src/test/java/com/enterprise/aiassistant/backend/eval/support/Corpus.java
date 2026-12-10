package com.enterprise.aiassistant.backend.eval.support;

import com.enterprise.aiassistant.backend.processing.extraction.dto.ExtractedText;
import com.enterprise.aiassistant.backend.processing.extraction.service.TextExtractionService;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.core.io.FileSystemResource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Bộ tài liệu dùng để đánh giá (eval/corpus/<version>/manifest.json). Mỗi tài liệu có doc_id dạng chữ
// (dùng trong dataset) và numeric_id cố định (ghi vào payload Qdrant ở documentId/documentVersionId như
// ứng dụng thật), nên dataset không phụ thuộc id của PostgreSQL hay chunk id.
public final class Corpus {

    public record Doc(String docId, long numericId, String title, Path file, String mimeType, String extension,
                      String expectedSha256, String language) {
    }

    private final Path dir;
    private final String version;
    private final Map<String, Doc> byId = new LinkedHashMap<>();
    private final Map<Long, Doc> byNumericId = new LinkedHashMap<>();
    private final Map<String, ExtractedText> extracted = new ConcurrentHashMap<>();

    public Corpus(Path corpusDir) {
        this.dir = corpusDir;
        JsonNode manifest = EvalIo.readJson(corpusDir.resolve("manifest.json"));
        this.version = manifest.path("version").asText();
        for (JsonNode node : manifest.path("documents")) {
            Doc doc = new Doc(
                    node.path("doc_id").asText(),
                    node.path("numeric_id").asLong(),
                    node.path("title").asText(),
                    corpusDir.resolve(node.path("file").asText()),
                    node.path("mime_type").asText(),
                    node.path("extension").asText(),
                    node.path("sha256").isMissingNode() || node.path("sha256").isNull() ? null : node.path("sha256").asText(),
                    node.path("language").asText(null)
            );
            byId.put(doc.docId(), doc);
            byNumericId.put(doc.numericId(), doc);
        }
    }

    public List<Doc> documents() {
        return new ArrayList<>(byId.values());
    }

    public Doc require(String docId) {
        Doc doc = byId.get(docId);
        if (doc == null) {
            throw new IllegalArgumentException("Unknown corpus doc_id: " + docId);
        }
        return doc;
    }

    public String docIdOf(Long numericId) {
        Doc doc = numericId == null ? null : byNumericId.get(numericId);
        return doc == null ? null : doc.docId();
    }

    public String version() {
        return version;
    }

    // Kiểm tra file tài liệu tồn tại và đúng checksum trong manifest; trả checksum thực tế.
    public Map<String, String> verify() {
        Map<String, String> actual = new LinkedHashMap<>();
        for (Doc doc : byId.values()) {
            if (!Files.exists(doc.file())) {
                throw new IllegalStateException("Corpus file missing: " + doc.file()
                        + " (see eval/corpus/README.md for how to obtain it)");
            }
            String sha = EvalIo.sha256(doc.file());
            if (doc.expectedSha256() != null && !doc.expectedSha256().equalsIgnoreCase(sha)) {
                throw new IllegalStateException("Corpus checksum mismatch for " + doc.docId() + ": manifest "
                        + doc.expectedSha256() + " but file is " + sha + ". Update the manifest deliberately if the "
                        + "document really changed, and re-index.");
            }
            actual.put(doc.docId(), sha);
        }
        return actual;
    }

    public String fingerprint() {
        return EvalIo.sha256(verify().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    // Trích xuất bằng chính TextExtractionService của ứng dụng (Tika), cache trong bộ nhớ.
    public ExtractedText extract(Doc doc, TextExtractionService extractionService) {
        return extracted.computeIfAbsent(doc.docId(),
                id -> extractionService.extract(new FileSystemResource(doc.file()), doc.mimeType()));
    }

    public Path dir() {
        return dir;
    }
}
