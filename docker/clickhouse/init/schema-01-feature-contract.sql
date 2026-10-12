-- 已有实例的增量结构变更；新实例由 schema-00-layered.sql 一次创建。
USE crypto_data;

ALTER TABLE ads_feature_snapshot_1m
    ADD COLUMN IF NOT EXISTS macd_ratio Nullable(Decimal(18, 10)) AFTER vol;
ALTER TABLE ads_feature_snapshot_1m
    ADD COLUMN IF NOT EXISTS realized_volatility_20 Nullable(Decimal(18, 10)) AFTER macd_ratio;
ALTER TABLE ads_feature_snapshot_1m
    ADD COLUMN IF NOT EXISTS closed_at Nullable(DateTime) AFTER feature_set_hash;
ALTER TABLE ads_feature_snapshot_1m
    ADD COLUMN IF NOT EXISTS available_at Nullable(DateTime) AFTER closed_at;
ALTER TABLE ads_feature_snapshot_1m
    ADD COLUMN IF NOT EXISTS feature_spec_digest String DEFAULT '' AFTER available_at;
