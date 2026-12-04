package com.agrimax.ai.rag.repository;

import com.agrimax.ai.rag.entity.KnowledgeDocument;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface KnowledgeDocumentRepository extends JpaRepository<KnowledgeDocument, UUID> {

    @Query("""
            SELECT d FROM KnowledgeDocument d
            WHERE d.scope = 'GLOBAL'
               OR (:userId IS NOT NULL AND d.scope = 'USER' AND d.ownerUserId = :userId)
               OR (:sessionId IS NOT NULL AND d.scope = 'SESSION' AND d.sessionId = :sessionId)
            ORDER BY d.createdAt DESC
            """)
    List<KnowledgeDocument> findAccessibleCandidates(
            @Param("userId") UUID userId,
            @Param("sessionId") String sessionId
    );

    List<KnowledgeDocument> findByScopeOrderByCreatedAtDesc(String scope);

    List<KnowledgeDocument> findByScopeAndOwnerUserIdOrderByCreatedAtDesc(String scope, UUID ownerUserId);

    long countByScope(String scope);

    long countByScopeAndOwnerUserId(String scope, UUID ownerUserId);

    @Modifying
    void deleteByScopeAndOwnerUserIdAndSourceType(String scope, UUID ownerUserId, String sourceType);

    @Modifying
    void deleteByScopeAndSessionIdAndSourceType(String scope, String sessionId, String sourceType);
}
