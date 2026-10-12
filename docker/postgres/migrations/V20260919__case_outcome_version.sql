-- 在部署使用回标版本门槛的 API 之前执行；不会修改或删除已有案例。
-- 历史结果保持 NULL，不能仅因旧状态为 COMPLETED 就取得新口径的召回资格。
ALTER TABLE cog_case_library ADD COLUMN IF NOT EXISTS outcome_version VARCHAR(64);
