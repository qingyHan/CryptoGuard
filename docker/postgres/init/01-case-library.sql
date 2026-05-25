-- ==========================================
-- Case Library pgvector DDL Init Script
-- ==========================================
-- 绑定 PostgreSQL 向量检索案例库 schema
-- 
-- @author Qingyang Han
-- @since 1.0.0

-- 1. 启用 pgvector 扩展
CREATE EXTENSION IF NOT EXISTS vector;

-- 2. 创建相似案例历史记录表
CREATE TABLE IF NOT EXISTS cog_case_library (
    case_id VARCHAR(64) PRIMARY KEY,
    symbol VARCHAR(16) NOT NULL,
    trigger_time TIMESTAMP NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    message TEXT,
    -- 30维手工量化特征向量
    feature_vector vector(30) NOT NULL,
    -- 后续回填标签
    post_return_30m DECIMAL(12, 6),
    post_return_2h DECIMAL(12, 6),
    max_drawdown_30m DECIMAL(12, 6),
    max_drawdown_2h DECIMAL(12, 6),
    -- 回标状态: PENDING (待回填), COMPLETED (已回填), FAILED (回填失败)
    status VARCHAR(20) DEFAULT 'PENDING' NOT NULL,
    error_message TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL
);

-- 3. 创建核心索引提升检索与标签匹配吞吐
CREATE INDEX IF NOT EXISTS idx_cog_case_library_symbol ON cog_case_library(symbol);
CREATE INDEX IF NOT EXISTS idx_cog_case_library_status ON cog_case_library(status);
CREATE INDEX IF NOT EXISTS idx_cog_case_library_trigger_time ON cog_case_library(trigger_time);

-- 4. 创建基于余弦距离的 IVFFLAT 索引，用于加速 30 维向量召回检索
-- 根据 pgvector 规范，使用 1 - (vector <=> ?::vector) 时推荐使用 ivfflat (vector_cosine_ops)
-- 为了防止空表建立索引抛出异常，通常在生产环境中在有一定数据后才建议建立此索引。此处在 DDL 中添加，确保架构规范性。
CREATE INDEX IF NOT EXISTS idx_cog_case_library_vector ON cog_case_library 
USING ivfflat (feature_vector vector_cosine_ops) WITH (lists = 100);
