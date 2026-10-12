-- 为已有部署补齐 LLM 调用审计字段；新建表由 schema-00-layered.sql 直接创建完整结构。
USE crypto_data;

ALTER TABLE cog_llm_call_log ADD COLUMN IF NOT EXISTS provider LowCardinality(String) DEFAULT '' AFTER model;
ALTER TABLE cog_llm_call_log ADD COLUMN IF NOT EXISTS cached UInt8 DEFAULT 0 AFTER cost_usd;
ALTER TABLE cog_llm_call_log ADD COLUMN IF NOT EXISTS fallback_used UInt8 DEFAULT 0 AFTER cached;
ALTER TABLE cog_llm_call_log ADD COLUMN IF NOT EXISTS fallback_reason String DEFAULT '' AFTER fallback_used;
