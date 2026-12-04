package com.agrimax.ai.rag.dto;

import com.agrimax.ai.rag.entity.ConversationTurn;

import java.util.List;

public record RagContext(
        List<RetrievedChunk> chunks,
        List<ConversationTurn> recentTurns,
        String formattedPromptBlock,
        List<String> sourceTitles
) {
    public static RagContext empty() {
        return new RagContext(List.of(), List.of(), "", List.of());
    }

    public boolean isEmpty() {
        return (chunks == null || chunks.isEmpty()) && (recentTurns == null || recentTurns.isEmpty());
    }
}
