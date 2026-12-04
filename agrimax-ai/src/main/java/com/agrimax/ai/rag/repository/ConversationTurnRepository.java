package com.agrimax.ai.rag.repository;

import com.agrimax.ai.rag.entity.ConversationTurn;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface ConversationTurnRepository extends JpaRepository<ConversationTurn, UUID> {

    List<ConversationTurn> findTop20ByUserIdOrderByCreatedAtDesc(UUID userId);

    List<ConversationTurn> findTop20BySessionIdOrderByCreatedAtDesc(String sessionId);

    long countByUserId(UUID userId);

    @Modifying
    void deleteByUserId(UUID userId);

    @Modifying
    void deleteBySessionId(String sessionId);
}
