-- =============================================
-- AgriMax V5 Migration: Hybrid RAG Knowledge & Persistent Memory
-- =============================================

CREATE SCHEMA IF NOT EXISTS ai;

CREATE TABLE IF NOT EXISTS ai.knowledge_documents (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    scope           VARCHAR(20) NOT NULL DEFAULT 'GLOBAL',
    owner_user_id   UUID,
    session_id      VARCHAR(120),
    source_type     VARCHAR(40) NOT NULL DEFAULT 'PLATFORM_DOC',
    title           VARCHAR(255) NOT NULL,
    content         TEXT NOT NULL,
    chunk_index     INT NOT NULL DEFAULT 0,
    parent_doc_id   UUID,
    language        VARCHAR(10) DEFAULT 'en',
    metadata        JSONB,
    embedding_json  TEXT,
    embedding_model VARCHAR(80),
    created_at      TIMESTAMPTZ DEFAULT NOW(),
    updated_at      TIMESTAMPTZ DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS ai.conversation_turns (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    session_id  VARCHAR(120) NOT NULL,
    user_id     UUID,
    role        VARCHAR(20) NOT NULL,
    content     TEXT NOT NULL,
    intent      VARCHAR(50),
    language    VARCHAR(10),
    metadata    JSONB,
    created_at  TIMESTAMPTZ DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_kb_scope_owner
    ON ai.knowledge_documents(scope, owner_user_id);

CREATE INDEX IF NOT EXISTS idx_kb_session
    ON ai.knowledge_documents(session_id);

CREATE INDEX IF NOT EXISTS idx_kb_parent
    ON ai.knowledge_documents(parent_doc_id);

CREATE INDEX IF NOT EXISTS idx_kb_fts
    ON ai.knowledge_documents
    USING GIN (to_tsvector('simple', coalesce(title, '') || ' ' || coalesce(content, '')));

CREATE INDEX IF NOT EXISTS idx_turns_session_created
    ON ai.conversation_turns(session_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_turns_user_created
    ON ai.conversation_turns(user_id, created_at DESC);
