package com.agrimax.ai.rag.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "knowledge_documents", schema = "ai")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class KnowledgeDocument {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 20)
    @Builder.Default
    private String scope = "GLOBAL"; // GLOBAL | USER | SESSION

    @Column(name = "owner_user_id")
    private UUID ownerUserId;

    @Column(name = "session_id", length = 120)
    private String sessionId;

    @Column(name = "source_type", nullable = false, length = 40)
    @Builder.Default
    private String sourceType = "PLATFORM_DOC";

    @Column(nullable = false, length = 255)
    private String title;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "chunk_index", nullable = false)
    @Builder.Default
    private Integer chunkIndex = 0;

    @Column(name = "parent_doc_id")
    private UUID parentDocId;

    @Column(length = 10)
    @Builder.Default
    private String language = "en";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private Map<String, Object> metadata;

    @Column(name = "embedding_json", columnDefinition = "TEXT")
    private String embeddingJson;

    @Column(name = "embedding_model", length = 80)
    private String embeddingModel;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private Instant updatedAt;
}
