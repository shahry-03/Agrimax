package com.agrimax.ai.rag;

import com.agrimax.ai.rag.dto.RagContext;
import com.agrimax.ai.rag.entity.ConversationTurn;
import com.agrimax.ai.rag.entity.KnowledgeDocument;
import com.agrimax.ai.rag.repository.ConversationTurnRepository;
import com.agrimax.ai.rag.repository.KnowledgeDocumentRepository;
import com.agrimax.ai.rag.service.EmbeddingService;
import com.agrimax.ai.rag.service.RagPipelineService;
import com.agrimax.ai.rag.service.TextChunker;
import com.agrimax.common.exception.UnauthorizedException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RagPipelineServiceTest {

    private KnowledgeDocumentRepository docRepo;
    private ConversationTurnRepository turnRepo;
    private TextChunker chunker;
    private EmbeddingService embeddingService;
    private RagPipelineService ragService;

    @BeforeEach
    void setUp() {
        docRepo = mock(KnowledgeDocumentRepository.class);
        turnRepo = mock(ConversationTurnRepository.class);
        chunker = new TextChunker();
        embeddingService = new EmbeddingService("", "https://example.invalid", "text-embedding-004", false, new ObjectMapper());
        ragService = new RagPipelineService(
                docRepo, turnRepo, chunker, embeddingService,
                true, 200, 40, 5, 10, 0.10
        );

        when(docRepo.saveAll(any())).thenAnswer(inv -> {
            List<KnowledgeDocument> docs = inv.getArgument(0);
            for (KnowledgeDocument d : docs) {
                if (d.getId() == null) d.setId(UUID.randomUUID());
                if (d.getCreatedAt() == null) d.setCreatedAt(Instant.now());
            }
            return docs;
        });
    }

    @Test
    void textChunkerSplitsLongDocumentWithOverlap() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            sb.append("Sentence number ").append(i).append(" discusses Pakistani wheat irrigation and mandi pricing. ");
        }
        List<String> chunks = chunker.chunk(sb.toString(), 220, 50);
        assertTrue(chunks.size() >= 3);
        assertTrue(chunks.stream().allMatch(c -> !c.isBlank() && c.length() <= 240));
    }

    @Test
    void embeddingServiceRanksRelevantAgricultureTextHigher() {
        EmbeddingService.EmbeddingVector query = embeddingService.embed("wheat irrigation urea fertilizer rabi");
        EmbeddingService.EmbeddingVector wheat = embeddingService.embed("Pakistan Rabi wheat irrigation schedule and urea fertilizer");
        EmbeddingService.EmbeddingVector login = embeddingService.embed("Buyer two factor authentication backup codes");

        double simWheat = EmbeddingService.cosineSimilarity(query.values(), wheat.values());
        double simLogin = EmbeddingService.cosineSimilarity(query.values(), login.values());

        assertEquals(EmbeddingService.LOCAL_MODEL, query.model());
        assertTrue(simWheat > simLogin, "Expected wheat similarity (" + simWheat + ") > login similarity (" + simLogin + ")");
    }

    @Test
    void ingestDocumentChunksAndEmbedsAllPieces() {
        UUID userId = UUID.randomUUID();
        String content = "My farm in Multan grows 12 acres of Super Basmati rice. ".repeat(8);

        List<KnowledgeDocument> saved = ragService.ingestDocument(
                "My Farm Context", content, "USER", "USER_FACT", userId, null, "en", Map.of("city", "Multan")
        );

        assertFalse(saved.isEmpty());
        assertTrue(saved.size() >= 2);
        assertEquals(userId, saved.get(0).getOwnerUserId());
        assertEquals("USER", saved.get(0).getScope());
        assertEquals(EmbeddingService.LOCAL_MODEL, saved.get(0).getEmbeddingModel());
        assertNotNull(saved.get(0).getEmbeddingJson());
    }

    @Test
    void recordTurnAndMemorizePersistsTurnsAndSubstantiveMemoryOnly() {
        UUID userId = UUID.randomUUID();

        ragService.recordTurnAndMemorize(
                userId.toString(), userId,
                "When should I irrigate my wheat crop in Multan?",
                "Irrigate 20-25 days after sowing at crown root initiation.",
                null,
                "GET_RECOMMENDATION", "en"
        );

        verify(turnRepo, times(2)).save(any(ConversationTurn.class));
        verify(docRepo, times(1)).saveAll(any());

        reset(turnRepo, docRepo);

        ragService.recordTurnAndMemorize(
                userId.toString(), userId,
                "Open marketplace",
                "Opening Marketplace.",
                null,
                "NAVIGATE", "en"
        );

        verify(turnRepo, times(2)).save(any(ConversationTurn.class));
        verify(docRepo, never()).saveAll(any());
    }

    @Test
    void retrieveContextCombinesRankedChunksAndChronologicalTurns() {
        UUID userId = UUID.randomUUID();

        KnowledgeDocument escrowDoc = buildDoc("GLOBAL", null, "Escrow Delivery OTP",
                "Escrow funds remain HELD until the buyer verifies the 6-digit delivery OTP.");
        KnowledgeDocument wheatDoc = buildDoc("USER", userId, "Multan Wheat Farm",
                "User grows 10 acres of wheat in Multan and prefers morning irrigation.");

        when(docRepo.findAccessibleCandidates(userId, userId.toString()))
                .thenReturn(List.of(escrowDoc, wheatDoc));

        // Repository returns newest-first; service reverses to chronological order
        ConversationTurn newer = ConversationTurn.builder()
                .id(UUID.randomUUID()).userId(userId).sessionId(userId.toString())
                .role("ASSISTANT").content("Wheat in Multan is 3900 PKR/maund.").createdAt(Instant.now()).build();
        ConversationTurn older = ConversationTurn.builder()
                .id(UUID.randomUUID()).userId(userId).sessionId(userId.toString())
                .role("USER").content("I grow wheat in Multan.").createdAt(Instant.now().minusSeconds(30)).build();

        when(turnRepo.findTop20ByUserIdOrderByCreatedAtDesc(userId))
                .thenReturn(List.of(newer, older));

        RagContext ctx = ragService.retrieveContext("How should I irrigate my Multan wheat?", userId, userId.toString(), 3);

        assertFalse(ctx.chunks().isEmpty());
        assertEquals("Multan Wheat Farm", ctx.chunks().get(0).title());
        assertEquals(2, ctx.recentTurns().size());
        assertEquals("USER", ctx.recentTurns().get(0).getRole());
        assertTrue(ctx.formattedPromptBlock().contains("Multan Wheat Farm"));
        assertTrue(ctx.formattedPromptBlock().contains("Recent Conversation History"));
    }

    @Test
    void deleteDocumentEnforcesUserOwnershipAndAdminForGlobal() {
        UUID owner = UUID.randomUUID();
        UUID intruder = UUID.randomUUID();
        KnowledgeDocument userDoc = buildDoc("USER", owner, "Private Note", "Secret farm note");
        KnowledgeDocument globalDoc = buildDoc("GLOBAL", null, "Platform Spec", "Global doc");

        when(docRepo.findById(userDoc.getId())).thenReturn(Optional.of(userDoc));
        when(docRepo.findById(globalDoc.getId())).thenReturn(Optional.of(globalDoc));

        assertThrows(UnauthorizedException.class, () -> ragService.deleteDocument(userDoc.getId(), intruder, false));
        assertThrows(UnauthorizedException.class, () -> ragService.deleteDocument(globalDoc.getId(), owner, false));

        ragService.deleteDocument(userDoc.getId(), owner, false);
        verify(docRepo).delete(userDoc);
    }

    private KnowledgeDocument buildDoc(String scope, UUID ownerId, String title, String content) {
        EmbeddingService.EmbeddingVector vec = embeddingService.embed(title + "\n" + content);
        return KnowledgeDocument.builder()
                .id(UUID.randomUUID())
                .scope(scope)
                .ownerUserId(ownerId)
                .sourceType("PLATFORM_DOC")
                .title(title)
                .content(content)
                .chunkIndex(0)
                .embeddingJson(embeddingService.toJson(vec.values()))
                .embeddingModel(vec.model())
                .createdAt(Instant.now())
                .build();
    }
}
