-- ==========================================
-- 案例库 pgvector 初始化 DDL
-- ==========================================
-- 绑定 PostgreSQL 向量检索案例库 schema

-- 1. 启用 pgvector 扩展
CREATE EXTENSION IF NOT EXISTS vector;

-- 2. 创建相似案例历史记录表
CREATE TABLE IF NOT EXISTS cog_case_library (
    case_id VARCHAR(64) PRIMARY KEY,
    symbol VARCHAR(16) NOT NULL,
    trigger_time TIMESTAMP NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    message TEXT,
    -- 兼容历史数据的旧向量列；新写入同时写 representation_vector。
    feature_vector vector(30) NOT NULL,
    representation_version VARCHAR(64) NOT NULL DEFAULT 'case-technical-30d-l2-normalized-v2-2026-08',
    representation_digest CHAR(64) NOT NULL DEFAULT 'bbf01139be62fd397d41b27d390c915d2e92ff0c0008513e2620d132968bfdae',
    representation_vector vector(30),
    -- 后续回填标签
    post_return_30m DECIMAL(12, 6),
    post_return_2h DECIMAL(12, 6),
    max_drawdown_30m DECIMAL(12, 6),
    max_drawdown_2h DECIMAL(12, 6),
    -- 旧结果不自动获得新资格；只有当前算法成功回标后写入版本。
    outcome_version VARCHAR(64),
    -- 回标状态：PENDING / WAITING_DATA / DATA_UNAVAILABLE / COMPLETED / FAILED。
    -- COMPLETED 还必须具有当前 outcome_version 才允许召回。
    status VARCHAR(20) DEFAULT 'PENDING' NOT NULL,
    error_message TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL
);

-- 已存在的开发数据库也能安全加载新元数据；历史向量保持不可检索，等待重新向量化。
ALTER TABLE cog_case_library ADD COLUMN IF NOT EXISTS representation_version VARCHAR(64)
    NOT NULL DEFAULT 'legacy-unavailable';
ALTER TABLE cog_case_library ADD COLUMN IF NOT EXISTS representation_digest CHAR(64)
    NOT NULL DEFAULT 'legacy-unavailable';
ALTER TABLE cog_case_library ADD COLUMN IF NOT EXISTS representation_vector vector(30);
ALTER TABLE cog_case_library ADD COLUMN IF NOT EXISTS outcome_version VARCHAR(64);

-- 3. 创建核心索引提升检索与标签匹配吞吐
CREATE INDEX IF NOT EXISTS idx_cog_case_library_symbol ON cog_case_library(symbol);
CREATE INDEX IF NOT EXISTS idx_cog_case_library_status ON cog_case_library(status);
CREATE INDEX IF NOT EXISTS idx_cog_case_library_trigger_time ON cog_case_library(trigger_time);

-- 4. 新表征只使用 L2 距离；旧 cosine 列不再参与线上召回。
CREATE INDEX IF NOT EXISTS idx_cog_case_library_representation_l2 ON cog_case_library
USING hnsw (representation_vector vector_l2_ops)
WHERE representation_vector IS NOT NULL
  AND representation_digest = 'bbf01139be62fd397d41b27d390c915d2e92ff0c0008513e2620d132968bfdae';
