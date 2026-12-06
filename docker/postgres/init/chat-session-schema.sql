-- 会话状态由认知侧车独占。环境初始化时一次性建立持久化合同。
BEGIN;

CREATE TABLE cog_chat_session (
    session_id VARCHAR(64) PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    symbol VARCHAR(32),
    title TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT cog_chat_session_valid_owner CHECK (tenant_id > 0 AND user_id > 0)
);

CREATE TABLE cog_chat_message (
    message_id VARCHAR(64) PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL,
    role VARCHAR(16) NOT NULL,
    content TEXT NOT NULL,
    steps JSONB,
    view_spec JSONB,
    grounded BOOLEAN,
    evidence_count INTEGER,
    data_missing_reason TEXT,
    request_id VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE cog_chat_turn (
    session_id VARCHAR(64) NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    response JSONB,
    request_fingerprint VARCHAR(64) NOT NULL,
    owner_token UUID,
    lease_acquired_at TIMESTAMPTZ,
    lease_renewed_at TIMESTAMPTZ,
    lease_expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (session_id, request_id),
    CONSTRAINT cog_chat_turn_completed_response CHECK (
        status <> 'COMPLETED' OR (response IS NOT NULL AND jsonb_typeof(response) = 'object')
    )
);

CREATE INDEX idx_cog_chat_session_owner
    ON cog_chat_session (tenant_id, user_id, updated_at DESC);
CREATE INDEX idx_cog_chat_message_session ON cog_chat_message (session_id, created_at);
CREATE INDEX idx_cog_chat_message_session_request
    ON cog_chat_message (session_id, request_id) WHERE request_id IS NOT NULL;
CREATE INDEX idx_cog_chat_turn_lease ON cog_chat_turn (session_id, status, lease_expires_at);

COMMIT;
