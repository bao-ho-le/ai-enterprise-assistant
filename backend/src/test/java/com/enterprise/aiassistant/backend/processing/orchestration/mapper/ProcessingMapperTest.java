package com.enterprise.aiassistant.backend.processing.orchestration.mapper;

import com.enterprise.aiassistant.backend.document.entity.DocumentChunk;
import com.enterprise.aiassistant.backend.document.entity.DocumentText;
import com.enterprise.aiassistant.backend.document.entity.DocumentVersion;
import com.enterprise.aiassistant.backend.document.enums.ExtractionMethod;
import com.enterprise.aiassistant.backend.processing.extraction.dto.ExtractedText;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link ProcessingMapper}: entity projections.
 */
class ProcessingMapperTest {

    private final ProcessingMapper mapper = new ProcessingMapper();

    @Test
    void shouldMapExtractedTextToDocumentText() {

        DocumentVersion version = DocumentVersion.builder().id(1L).build();

        ExtractedText extractedText = ExtractedText.builder()
                .content("full text")
                .pages(List.of("page one"))
                .extractionMethod(ExtractionMethod.DIRECT_TEXT)
                .language("en")
                .build();

        DocumentText documentText = mapper.toDocumentText(version, extractedText);

        assertThat(documentText.getDocumentVersion()).isSameAs(version);
        assertThat(documentText.getContent()).isEqualTo("full text");
        assertThat(documentText.getExtractionMethod()).isEqualTo(ExtractionMethod.DIRECT_TEXT);
        assertThat(documentText.getLanguage()).isEqualTo("en");
    }

    @Test
    void shouldMapTextSegmentToDocumentChunk() {

        DocumentVersion version = DocumentVersion.builder().id(2L).build();

        TextSegment segment = TextSegment.from("chunk text", new Metadata()
                .put(CHUNK_INDEX, 4)
                .put(PAGE_NUMBER, 3)
                .put(START_CHAR, 10)
                .put(END_CHAR, 20)
                .put(TOKEN_COUNT, 2));

        DocumentChunk chunk = mapper.toDocumentChunk(version, segment);

        assertThat(chunk.getDocumentVersion()).isSameAs(version);
        assertThat(chunk.getChunkIndex()).isEqualTo(4);
        assertThat(chunk.getContent()).isEqualTo("chunk text");
        assertThat(chunk.getPageNumber()).isEqualTo(3);
        assertThat(chunk.getStartChar()).isEqualTo(10);
        assertThat(chunk.getEndChar()).isEqualTo(20);
        assertThat(chunk.getTokenCount()).isEqualTo(2);
    }
}
