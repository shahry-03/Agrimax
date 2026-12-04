package com.agrimax.ai.rag.service;

import com.agrimax.ai.rag.dto.RagContext;
import com.agrimax.ai.rag.dto.RetrievedChunk;
import com.agrimax.ai.rag.entity.ConversationTurn;
import com.agrimax.ai.rag.entity.KnowledgeDocument;
import com.agrimax.ai.rag.repository.ConversationTurnRepository;
import com.agrimax.ai.rag.repository.KnowledgeDocumentRepository;
import com.agrimax.common.exception.ResourceNotFoundException;
import com.agrimax.common.exception.UnauthorizedException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Core Hybrid RAG Pipeline:
 * 1. Chunk & embed global project knowledge and user/session memory into PostgreSQL.
 * 2. Persist conversation turns across sessions and server restarts.
 * 3. Retrieve relevant knowledge + recent history via hybrid semantic + lexical scoring.
 */
@Slf4j
@Service
public class RagPipelineService {

    private static final Set<String> TRIVIAL_INTENTS = Set.of(
            "STOP_LISTENING", "GO_BACK", "NAVIGATE"
    );

    private final KnowledgeDocumentRepository docRepo;
    private final ConversationTurnRepository turnRepo;
    private final TextChunker chunker;
    private final EmbeddingService embeddingService;

    private final boolean enabled;
    private final int chunkSize;
    private final int chunkOverlap;
    private final int defaultTopK;
    private final int defaultRecentTurns;
    private final double minScore;

    @Autowired
    public RagPipelineService(
            KnowledgeDocumentRepository docRepo,
            ConversationTurnRepository turnRepo,
            TextChunker chunker,
            EmbeddingService embeddingService,
            @Value("${agrimax.ai.rag.enabled:true}") boolean enabled,
            @Value("${agrimax.ai.rag.chunk-size:600}") int chunkSize,
            @Value("${agrimax.ai.rag.chunk-overlap:100}") int chunkOverlap,
            @Value("${agrimax.ai.rag.top-k:5}") int defaultTopK,
            @Value("${agrimax.ai.rag.recent-turns:10}") int defaultRecentTurns,
            @Value("${agrimax.ai.rag.min-score:0.12}") double minScore) {
        this.docRepo = docRepo;
        this.turnRepo = turnRepo;
        this.chunker = chunker;
        this.embeddingService = embeddingService;
        this.enabled = enabled;
        this.chunkSize = chunkSize;
        this.chunkOverlap = chunkOverlap;
        this.defaultTopK = defaultTopK;
        this.defaultRecentTurns = defaultRecentTurns;
        this.minScore = minScore;
    }

    public boolean isEnabled() {
        return enabled;
    }

    @Transactional
    public List<KnowledgeDocument> ingestDocument(
            String title,
            String content,
            String scope,
            String sourceType,
            UUID ownerUserId,
            String sessionId,
            String language,
            Map<String, Object> metadata) {

        if (content == null || content.isBlank()) {
            return List.of();
        }

        String safeScope = normalizeScope(scope);
        String safeTitle = (title != null && !title.isBlank()) ? title.trim() : "AgriMax Knowledge";
        String safeSource = (sourceType != null && !sourceType.isBlank()) ? sourceType.trim() : "PLATFORM_DOC";
        String safeLang = (language != null && !language.isBlank()) ? language.trim() : "en";

        UUID parentId = UUID.randomUUID();
        List<String> chunks = chunker.chunk(content, chunkSize, chunkOverlap);
        List<KnowledgeDocument> toSave = new ArrayList<>(chunks.size());

        for (int i = 0; i < chunks.size(); i++) {
            String piece = chunks.get(i);
            EmbeddingService.EmbeddingVector vec = embeddingService.embed(safeTitle + "\n" + piece);
            toSave.add(KnowledgeDocument.builder()
                    .scope(safeScope)
                    .ownerUserId("USER".equals(safeScope) ? ownerUserId : null)
                    .sessionId("SESSION".equals(safeScope) ? sessionId : null)
                    .sourceType(safeSource)
                    .title(safeTitle)
                    .content(piece)
                    .chunkIndex(i)
                    .parentDocId(parentId)
                    .language(safeLang)
                    .metadata(metadata)
                    .embeddingJson(embeddingService.toJson(vec.values()))
                    .embeddingModel(vec.model())
                    .build());
        }

        List<KnowledgeDocument> saved = docRepo.saveAll(toSave);
        log.info("[RAG] Ingested '{}' (scope={}, source={}, chunks={})", safeTitle, safeScope, safeSource, saved.size());
        return saved;
    }

    @Transactional
    public void recordTurnAndMemorize(
            String sessionId,
            UUID userId,
            String userText,
            String assistantEn,
            String assistantUr,
            String intent,
            String language) {

        if (!enabled || userText == null || userText.isBlank()) {
            return;
        }

        String safeSession = (sessionId != null && !sessionId.isBlank())
                ? sessionId
                : (userId != null ? userId.toString() : "anonymous");

        try {
            turnRepo.save(ConversationTurn.builder()
                    .sessionId(safeSession)
                    .userId(userId)
                    .role("USER")
                    .content(userText.trim())
                    .intent(intent)
                    .language(language)
                    .build());

            String reply = "ur".equalsIgnoreCase(language)
                    ? firstNonBlank(assistantUr, assistantEn)
                    : firstNonBlank(assistantEn, assistantUr);

            if (reply != null) {
                turnRepo.save(ConversationTurn.builder()
                        .sessionId(safeSession)
                        .userId(userId)
                        .role("ASSISTANT")
                        .content(reply.trim())
                        .intent(intent)
                        .language(language)
                        .build());
            }

            if (shouldMemorize(intent, userText, reply)) {
                String scope = userId != null ? "USER" : "SESSION";
                String summaryTitle = "Memory: " + truncate(userText.trim(), 60);
                String memoryBody = "User asked (" + safeIntent(intent) + "): " + userText.trim()
                        + (reply != null ? " | Assistant replied: " + truncate(reply.trim(), 240) : "");

                ingestDocument(
                        summaryTitle,
                        memoryBody,
                        scope,
                        "CONVERSATION_MEMORY",
                        userId,
                        safeSession,
                        language,
                        Map.of("intent", safeIntent(intent))
                );
            }
        } catch (Exception e) {
            log.warn("[RAG] Failed to persist conversation turn/memory: {}", e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public List<ConversationTurn> loadRecentTurns(UUID userId, String sessionId, int limit) {
        if (!enabled) return List.of();
        int safeLimit = Math.max(1, Math.min(limit, 20));
        try {
            List<ConversationTurn> desc = userId != null
                    ? turnRepo.findTop20ByUserIdOrderByCreatedAtDesc(userId)
                    : (sessionId != null && !sessionId.isBlank()
                            ? turnRepo.findTop20BySessionIdOrderByCreatedAtDesc(sessionId)
                            : List.of());

            if (desc.isEmpty()) return List.of();

            int count = Math.min(safeLimit, desc.size());
            List<ConversationTurn> chronological = new ArrayList<>(desc.subList(0, count));
            Collections.reverse(chronological);
            return chronological;
        } catch (Exception e) {
            log.debug("[RAG] Could not load recent turns: {}", e.getMessage());
            return List.of();
        }
    }

    @Transactional(readOnly = true)
    public RagContext retrieveContext(String query, UUID userId, String sessionId, Integer topKOverride) {
        if (!enabled || query == null || query.isBlank()) {
            return RagContext.empty();
        }

        int k = topKOverride != null && topKOverride > 0 ? topKOverride : defaultTopK;
        List<ConversationTurn> recent = loadRecentTurns(userId, sessionId, defaultRecentTurns);

        List<KnowledgeDocument> candidates;
        try {
            candidates = docRepo.findAccessibleCandidates(userId, sessionId);
        } catch (Exception e) {
            log.warn("[RAG] Candidate lookup failed: {}", e.getMessage());
            candidates = List.of();
        }

        List<RetrievedChunk> ranked = rankCandidates(query, candidates, k);
        List<String> titles = ranked.stream()
                .map(RetrievedChunk::title)
                .distinct()
                .toList();

        String formatted = formatPromptBlock(ranked, recent);
        return new RagContext(ranked, recent, formatted, titles);
    }

    @Transactional(readOnly = true)
    public List<KnowledgeDocument> listDocuments(String scope, UUID userId, boolean isAdmin) {
        String s = scope == null ? "USER" : scope.trim().toUpperCase(Locale.ROOT);
        if ("GLOBAL".equals(s)) {
            return docRepo.findByScopeOrderByCreatedAtDesc("GLOBAL");
        }
        if ("ALL".equals(s) && isAdmin) {
            return docRepo.findAll();
        }
        if ("ALL".equals(s)) {
            return docRepo.findAccessibleCandidates(userId, userId != null ? userId.toString() : null);
        }
        return userId != null
                ? docRepo.findByScopeAndOwnerUserIdOrderByCreatedAtDesc("USER", userId)
                : List.of();
    }

    @Transactional
    public void deleteDocument(UUID docId, UUID userId, boolean isAdmin) {
        KnowledgeDocument doc = docRepo.findById(docId)
                .orElseThrow(() -> new ResourceNotFoundException("Document not found: " + docId));
        if ("GLOBAL".equalsIgnoreCase(doc.getScope()) && !isAdmin) {
            throw new UnauthorizedException("Admin access required to delete global knowledge");
        }
        if ("USER".equalsIgnoreCase(doc.getScope()) && !isAdmin
                && (userId == null || !userId.equals(doc.getOwnerUserId()))) {
            throw new UnauthorizedException("You can only delete your own memories");
        }
        docRepo.delete(doc);
    }

    @Transactional
    public void clearUserMemory(UUID userId, String sessionId) {
        if (userId != null) {
            turnRepo.deleteByUserId(userId);
            docRepo.deleteByScopeAndOwnerUserIdAndSourceType("USER", userId, "CONVERSATION_MEMORY");
        }
        if (sessionId != null && !sessionId.isBlank()) {
            turnRepo.deleteBySessionId(sessionId);
            docRepo.deleteByScopeAndSessionIdAndSourceType("SESSION", sessionId, "CONVERSATION_MEMORY");
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getStats(UUID userId) {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("enabled", enabled);
        stats.put("embeddingModel", embeddingService.getConfiguredModel());
        stats.put("globalChunks", docRepo.countByScope("GLOBAL"));
        stats.put("userChunks", userId != null ? docRepo.countByScopeAndOwnerUserId("USER", userId) : 0L);
        stats.put("userTurns", userId != null ? turnRepo.countByUserId(userId) : 0L);
        return stats;
    }

    private List<RetrievedChunk> rankCandidates(String query, List<KnowledgeDocument> candidates, int k) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }

        EmbeddingService.EmbeddingVector queryVec = embeddingService.embed(query);
        Set<String> queryTokens = new HashSet<>(EmbeddingService.tokenize(query));

        record ScoredDoc(KnowledgeDocument doc, double score) {}
        List<ScoredDoc> scored = new ArrayList<>();

        for (KnowledgeDocument doc : candidates) {
            String docText = doc.getTitle() + " " + doc.getContent();
            Set<String> docTokens = new HashSet<>(EmbeddingService.tokenize(docText));
            double lexical = computeLexicalOverlap(queryTokens, docTokens);

            double score;
            if (queryVec.model().equals(doc.getEmbeddingModel())
                    && doc.getEmbeddingJson() != null
                    && !doc.getEmbeddingJson().isBlank()) {
                double[] docVec = embeddingService.fromJson(doc.getEmbeddingJson());
                double semantic = Math.max(0.0, EmbeddingService.cosineSimilarity(queryVec.values(), docVec));
                score = 0.65 * semantic + 0.35 * lexical;
            } else {
                score = lexical;
            }

            if ("USER".equalsIgnoreCase(doc.getScope()) && score > 0.0) {
                score += 0.05;
            }

            if (score >= minScore) {
                scored.add(new ScoredDoc(doc, Math.min(1.0, score)));
            }
        }

        scored.sort((a, b) -> Double.compare(b.score(), a.score()));

        List<RetrievedChunk> results = new ArrayList<>();
        Set<String> seenFingerprints = new HashSet<>();
        for (ScoredDoc sd : scored) {
            if (results.size() >= k) break;
            String fingerprint = sd.doc().getContent().trim().toLowerCase(Locale.ROOT);
            if (fingerprint.length() > 120) fingerprint = fingerprint.substring(0, 120);
            if (!seenFingerprints.add(fingerprint)) continue;

            results.add(new RetrievedChunk(
                    sd.doc().getId(),
                    sd.doc().getTitle(),
                    sd.doc().getContent(),
                    sd.doc().getScope(),
                    sd.doc().getSourceType(),
                    Math.round(sd.score() * 1000.0) / 1000.0,
                    sd.doc().getCreatedAt()
            ));
        }
        return results;
    }

    private double computeLexicalOverlap(Set<String> queryTokens, Set<String> docTokens) {
        if (queryTokens.isEmpty() || docTokens.isEmpty()) return 0.0;
        int matches = 0;
        for (String qt : queryTokens) {
            if (docTokens.contains(qt)) {
                matches++;
            }
        }
        if (matches == 0) return 0.0;
        double recall = (double) matches / queryTokens.size();
        double jaccard = (double) matches / (queryTokens.size() + docTokens.size() - matches);
        return 0.7 * recall + 0.3 * jaccard;
    }

    private String formatPromptBlock(List<RetrievedChunk> chunks, List<ConversationTurn> recent) {
        if ((chunks == null || chunks.isEmpty()) && (recent == null || recent.isEmpty())) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (chunks != null && !chunks.isEmpty()) {
            sb.append("=== Relevant Project & Farming Knowledge / User Memory ===\n");
            for (RetrievedChunk c : chunks) {
                sb.append("[").append(c.scope()).append(" · ").append(c.title()).append("]: ")
                  .append(c.content()).append("\n");
            }
        }
        if (recent != null && !recent.isEmpty()) {
            sb.append("\n=== Recent Conversation History ===\n");
            for (ConversationTurn turn : recent) {
                sb.append(turn.getRole()).append(": ").append(truncate(turn.getContent(), 220)).append("\n");
            }
        }
        return sb.toString().trim();
    }

    private boolean shouldMemorize(String intent, String userText, String reply) {
        if (intent != null && TRIVIAL_INTENTS.contains(intent.toUpperCase(Locale.ROOT))) {
            return false;
        }
        int totalLen = userText.trim().length() + (reply != null ? reply.trim().length() : 0);
        return totalLen >= 15;
    }

    private String normalizeScope(String scope) {
        if (scope == null) return "USER";
        String upper = scope.trim().toUpperCase(Locale.ROOT);
        if ("GLOBAL".equals(upper) || "USER".equals(upper) || "SESSION".equals(upper)) {
            return upper;
        }
        return "USER";
    }

    private String safeIntent(String intent) {
        return (intent == null || intent.isBlank()) ? "UNKNOWN" : intent;
    }

    private String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        if (b != null && !b.isBlank()) return b;
        return null;
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) + "..." : s;
    }
}
