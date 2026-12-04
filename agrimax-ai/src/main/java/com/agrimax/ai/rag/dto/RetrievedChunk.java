package com.agrimax.ai.rag.dto;

import java.time.Instant;
import java.util.UUID;

public record RetrievedChunk(
        UUID id,
        String title,
        String content,
        String scope,
        String sourceType,
        double score,
        Instant createdAt
) {}
