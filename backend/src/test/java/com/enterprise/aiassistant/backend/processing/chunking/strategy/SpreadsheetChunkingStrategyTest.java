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
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link SpreadsheetChunkingStrategy}: header re-injection, sheet grouping and
 * oversized row handling.
 */
class SpreadsheetChunkingStrategyTest {

    private final SpreadsheetChunkingStrategy strategy =
            new SpreadsheetChunkingStrategy(new ChunkingMapper(), new SlidingWindowSplitter());

    @Test
    void shouldReturnNoChunksForEmptyElements() {

        assertThat(strategy.chunk(extracted(List.of()))).isEmpty();
    }

    @Test
    void shouldEmitSingleChunkForHeaderOnlySheet() {

        List<TextSegment> chunks = strategy.chunk(extracted(List.of(row("id,name", 1))));

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).text()).isEqualTo("id,name");
        assertThat(chunks.get(0).metadata().getInteger(PAGE_NUMBER)).isEqualTo(1);
    }

    @Test
    void shouldKeepHeaderInFirstChunk() {

        List<TextSegment> chunks = strategy.chunk(extracted(List.of(
                row("id,name", 1),
                row("1,Alice", 1),
                row("2,Bob", 1)
        )));

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).text()).isEqualTo("id,name\n1,Alice\n2,Bob");
    }

    @Test
    void shouldReinjectHeaderWhenChunkIsFlushed() {

        String firstRow = "a".repeat(600);
        String secondRow = "b".repeat(600);

        List<TextSegment> chunks = strategy.chunk(extracted(List.of(
                row("header", 1),
                row(firstRow, 1),
                row(secondRow, 1)
        )));

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).text()).isEqualTo("header\n" + firstRow);
        assertThat(chunks.get(1).text()).isEqualTo("header\n" + secondRow);
        assertThat(chunks).extracting(chunk -> chunk.metadata().getInteger(CHUNK_INDEX)).containsExactly(0, 1);
    }

    @Test
    void shouldSplitOversizedRowAndPrefixEachPieceWithHeader() {

        String longRow = "x".repeat(SlidingWindowSplitter.CHUNK_SIZE * 2);

        List<TextSegment> chunks = strategy.chunk(extracted(List.of(
                row("header", 1),
                row(longRow, 1)
        )));

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk ->
                assertThat(chunk.text()).startsWith("header\n"));
    }

    @Test
    void shouldNotFlushHeaderOnlyBufferBeforeOversizedRow() {

        String longRow = "z".repeat(SlidingWindowSplitter.CHUNK_SIZE + 1);

        List<TextSegment> chunks = strategy.chunk(extracted(List.of(
                row("header", 1),
                row(longRow, 1)
        )));

        assertThat(chunks).noneSatisfy(chunk ->
                assertThat(chunk.text()).isEqualTo("header"));
    }

    @Test
    void shouldKeepChunkIndexContinuousAcrossSheets() {

        List<TextSegment> chunks = strategy.chunk(extracted(List.of(
                row("h1", 1),
                row("v1", 1),
                row("h2", 2),
                row("v2", 2)
        )));

        assertThat(chunks).hasSize(2);
        assertThat(chunks).extracting(chunk -> chunk.metadata().getInteger(CHUNK_INDEX)).containsExactly(0, 1);
        assertThat(chunks).extracting(chunk -> chunk.metadata().getInteger(PAGE_NUMBER)).containsExactly(1, 2);
        assertThat(chunks.get(0).text()).isEqualTo("h1\nv1");
        assertThat(chunks.get(1).text()).isEqualTo("h2\nv2");
    }

    // ===================== helpers =====================

    private static ExtractedText extracted(List<DocumentElement> elements) {

        return ExtractedText.builder()
                .content("content")
                .elements(elements)
                .build();
    }

    private static DocumentElement row(String content, int sheet) {

        return DocumentElement.builder()
                .type(ElementType.TABLE_ROW)
                .content(content)
                .pageNumber(sheet)
                .build();
    }
}
