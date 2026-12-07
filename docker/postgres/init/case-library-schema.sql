-- 开发案例库初始化合同。版本身份变更需重建旧案例表，不迁移或重算存量；不影响会话表。
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS cog_case_library (
    case_id VARCHAR(64) PRIMARY KEY CHECK (case_id ~ '^[a-f0-9]{64}$'),
    tenant_id BIGINT NOT NULL CHECK (tenant_id > 0),
    owner_id BIGINT CHECK (owner_id > 0),
    event_id VARCHAR(128) NOT NULL CHECK (event_id ~ '^[A-Za-z0-9][A-Za-z0-9._:-]*$'),
    event_revision BIGINT NOT NULL CHECK (event_revision > 0),
    symbol VARCHAR(20) NOT NULL,
    trigger_time TIMESTAMP NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    message TEXT,
    representation_version VARCHAR(64) NOT NULL,
    representation_digest CHAR(64) NOT NULL,
    representation_vector vector(30) NOT NULL,
    post_return_30m DECIMAL(12, 6),
    post_return_2h DECIMAL(12, 6),
    max_drawdown_30m DECIMAL(12, 6),
    max_drawdown_2h DECIMAL(12, 6),
    -- 只有当前算法成功提交后验后才写入资格版本。
    outcome_version VARCHAR(64),
    outcome_window_end TIMESTAMP,
    outcome_available_at TIMESTAMP,
    status VARCHAR(20) DEFAULT 'PENDING' NOT NULL
        CHECK (status IN ('PENDING', 'WAITING_DATA', 'DATA_UNAVAILABLE', 'COMPLETED', 'FAILED')),
    error_message TEXT,
    created_at TIMESTAMP DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC') NOT NULL,
    updated_at TIMESTAMP DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC') NOT NULL,
    UNIQUE (tenant_id, event_id, event_revision),
    CHECK (status <> 'COMPLETED' OR (outcome_version IS NOT NULL
        AND outcome_window_end IS NOT NULL AND outcome_available_at IS NOT NULL
        AND trigger_time < outcome_window_end AND outcome_window_end <= outcome_available_at
        AND created_at <= outcome_available_at))
);

CREATE INDEX IF NOT EXISTS idx_cog_case_library_symbol ON cog_case_library(symbol);
CREATE INDEX IF NOT EXISTS idx_cog_case_library_pending ON cog_case_library(trigger_time)
    WHERE status IN ('PENDING', 'WAITING_DATA');

CREATE INDEX IF NOT EXISTS idx_cog_case_library_representation_l2 ON cog_case_library
USING hnsw (representation_vector vector_l2_ops)
WHERE representation_digest = 'bbf01139be62fd397d41b27d390c915d2e92ff0c0008513e2620d132968bfdae';
