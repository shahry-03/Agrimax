package com.agrimax.ai.rag.service;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Paragraph- and sentence-aware overlapping text chunker for RAG ingestion.
 */
@Component
public class TextChunker {

    public List<String> chunk(String text, int chunkSize, int overlap) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String normalized = text.replace("\r\n", "\n")
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();

        int safeSize = Math.max(150, chunkSize);
        int safeOverlap = Math.max(0, Math.min(overlap, safeSize / 2));

        if (normalized.length() <= safeSize) {
            return List.of(normalized);
        }

        List<String> chunks = new ArrayList<>();
        int start = 0;
        int len = normalized.length();

        while (start < len) {
            int maxEnd = Math.min(len, start + safeSize);
            int end = maxEnd;

            if (maxEnd < len) {
                int searchFrom = start + (int) (safeSize * 0.55);
                int breakIdx = findNaturalBreak(normalized, searchFrom, maxEnd);
                if (breakIdx > start) {
                    end = breakIdx;
                }
            }

            String piece = normalized.substring(start, end).trim();
            if (!piece.isEmpty()) {
                chunks.add(piece);
            }

            if (end >= len) {
                break;
            }

            int nextStart = Math.max(start + 1, end - safeOverlap);
            // Snap nextStart forward past leading whitespace so chunks start cleanly
            while (nextStart < len && Character.isWhitespace(normalized.charAt(nextStart))) {
                nextStart++;
            }
            start = nextStart;
        }

        return chunks;
    }

    private int findNaturalBreak(String text, int minIdx, int maxIdx) {
        int para = text.lastIndexOf("\n\n", maxIdx);
        if (para >= minIdx) return para;

        int nl = text.lastIndexOf('\n', maxIdx);
        if (nl >= minIdx) return nl;

        for (int i = maxIdx - 1; i >= minIdx; i--) {
            char c = text.charAt(i);
            if (c == '.' || c == '!' || c == '?' || c == '۔') {
                return i + 1;
            }
        }

        int space = text.lastIndexOf(' ', maxIdx);
        if (space >= minIdx) return space;

        return maxIdx;
    }
}
