package com.enterprise.aiassistant.backend.processing.chunking.strategy;

import dev.langchain4j.data.segment.TextSegment;
import com.enterprise.aiassistant.backend.processing.chunking.mapper.ChunkingMapper;
import com.enterprise.aiassistant.backend.processing.chunking.support.SlidingWindowSplitter;
import com.enterprise.aiassistant.backend.processing.extraction.dto.DocumentElement;
import com.enterprise.aiassistant.backend.processing.extraction.dto.ExtractedText;
import com.enterprise.aiassistant.backend.processing.extraction.enums.ElementType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.CHUNK_INDEX;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.PAGE_NUMBER;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.START_CHAR;
import static com.enterprise.aiassistant.backend.ai.infrastructure.vectorstore.mapper.VectorStoreMapper.END_CHAR;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link DocumentChunkingStrategy}: page grouping, heading breadcrumbs, chunk index
 * continuity and sliding-window handling of oversized paragraphs.
 */
class DocumentChunkingStrategyTest {

    private final DocumentChunkingStrategy strategy =
            new DocumentChunkingStrategy(new ChunkingMapper(), new SlidingWindowSplitter());

    @Test
    void shouldReturnNoChunksWhenThereAreNoElements() {

        assertThat(strategy.chunk(extracted(List.of()))).isEmpty();
    }

    @Test
    void shouldGroupParagraphsByPageAndKeepOrder() {

        ExtractedText text = extracted(List.of(
                paragraph("first", 1),
                paragraph("second", 1),
                paragraph("third", 2)
        ));

        List<TextSegment> chunks = strategy.chunk(text);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).metadata().getInteger(PAGE_NUMBER)).isEqualTo(1);
        assertThat(chunks.get(0).text()).isEqualTo("first\nsecond");
        assertThat(chunks.get(1).metadata().getInteger(PAGE_NUMBER)).isEqualTo(2);
        assertThat(chunks.get(1).text()).isEqualTo("third");
        assertThat(chunks).extracting(chunk -> chunk.metadata().getInteger(CHUNK_INDEX)).containsExactly(0, 1);
    }

    @Test
    void shouldPrefixParagraphWithHeadingBreadcrumb() {

        ExtractedText text = extracted(List.of(
                heading("Chapter", 1, 1),
                paragraph("body", 1)
        ));

        assertThat(strategy.chunk(text).get(0).text()).isEqualTo("Chapter\nbody");
    }

    @Test
    void shouldNestHeadingsIntoPathAndDropSiblings() {

        String firstBody = "a".repeat(SlidingWindowSplitter.CHUNK_SIZE + 50);
        String secondBody = "b".repeat(SlidingWindowSplitter.CHUNK_SIZE + 50);

        ExtractedText text = extracted(List.of(
                heading("A", 1, 1),
                heading("B", 2, 1),
                paragraph(firstBody, 1),
                heading("C", 2, 1),
                paragraph(secondBody, 1)
        ));

        List<TextSegment> chunks = strategy.chunk(text);

        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);
        assertThat(chunks.get(0).text()).startsWith("A > B\n");
        assertThat(chunks.get(chunks.size() - 1).text()).startsWith("A > C\n");
        assertThat(chunks).noneSatisfy(chunk ->
                assertThat(chunk.text()).startsWith("A > B > C"));
    }

    @Test
    void shouldClearDeeperHeadingLevelsWhenParentChanges() {

        ExtractedText text = extracted(List.of(
                heading("A", 1, 1),
                heading("B", 2, 1),
                heading("New", 1, 1),
                paragraph("body", 1)
        ));

        assertThat(strategy.chunk(text).get(0).text()).isEqualTo("New\nbody");
    }

    @Test
    void shouldLimitBreadcrumbDepth() {

        ExtractedText text = extracted(List.of(
                heading("L1", 1, 1),
                heading("L2", 2, 1),
                heading("L3", 3, 1),
                heading("L4", 4, 1),
                paragraph("deep", 1)
        ));

        assertThat(strategy.chunk(text).get(0).text())
                .isEqualTo("L2 > L3 > L4\ndeep");
    }

    @Test
    void shouldSplitOversizedParagraphAndKeepBreadcrumbOnEveryPiece() {

        String longParagraph = "y".repeat(SlidingWindowSplitter.CHUNK_SIZE * 2);

        ExtractedText text = extracted(List.of(
                heading("Chapter", 1, 1),
                paragraph(longParagraph, 1)
        ));

        List<TextSegment> chunks = strategy.chunk(text);

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk ->
                assertThat(chunk.text()).startsWith("Chapter\n"));
    }

    @Test
    void shouldFlushBufferWhenAddingParagraphWouldExceedChunkSize() {

        String first = "a".repeat(600);
        String second = "b".repeat(600);

        ExtractedText text = extracted(List.of(
                paragraph(first, 1),
                paragraph(second, 1)
        ));

        List<TextSegment> chunks = strategy.chunk(text);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).text()).isEqualTo(first);
        assertThat(chunks.get(1).text()).isEqualTo(second);
    }

    @Test
    void shouldKeepChunkIndexContinuousAcrossPages() {

        ExtractedText text = extracted(List.of(
                paragraph("p1", 1),
                paragraph("p2", 2),
                paragraph("p3", 3)
        ));

        assertThat(strategy.chunk(text))
                .extracting(chunk -> chunk.metadata().getInteger(CHUNK_INDEX))
                .containsExactly(0, 1, 2);
    }

    @Test
    void shouldTrackCharacterOffsetsWithinPage() {

        ExtractedText text = extracted(List.of(
                paragraph("abc", 1),
                paragraph("def", 1)
        ));

        TextSegment chunk = strategy.chunk(text).get(0);

        assertThat(chunk.metadata().getInteger(START_CHAR)).isZero();
        assertThat(chunk.metadata().getInteger(END_CHAR)).isPositive();
    }

    // ===================== helpers =====================

    private static ExtractedText extracted(List<DocumentElement> elements) {

        return ExtractedText.builder()
                .content("content")
                .elements(elements)
                .build();
    }

    private static DocumentElement paragraph(String content, int page) {

        return DocumentElement.builder()
                .type(ElementType.PARAGRAPH)
                .content(content)
                .pageNumber(page)
                .build();
    }

    private static DocumentElement heading(String content, int level, int page) {

        return DocumentElement.builder()
                .type(ElementType.HEADING)
                .content(content)
                .headingLevel(level)
                .pageNumber(page)
                .build();
    }
}
