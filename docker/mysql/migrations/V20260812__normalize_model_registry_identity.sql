-- 将模型注册表中的历史引导身份收敛到当前唯一的确定性基线与线性候选。
-- 基线迁移不可修改；本迁移在其之后幂等执行，保留审计表中的历史记录。

UPDATE model_registry_entries AS legacy
LEFT JOIN model_registry_entries AS current_identity
  ON current_identity.role = 'baseline'
 AND current_identity.model_name = 'rule-baseline'
SET legacy.model_name = 'rule-baseline',
    legacy.model_version = 'rule-baseline-2026-08',
    legacy.feature_version = 'technical-1m',
    legacy.training_window = 'deterministic-rule-spec-2026-08',
    legacy.artifact_uri = 'rules://deterministic-signal-score',
    legacy.artifact_sha256 = 'c6bebea94fb82254ccfc6519877f04d42f3c093f5a638472c23445da24aff4b1',
    legacy.training_dataset = 'rules://deterministic-signal-score',
    legacy.updated_at = CURRENT_TIMESTAMP
WHERE legacy.role = 'baseline'
  AND legacy.model_name = 'stat-v1'
  AND legacy.model_version = 'stat-v1.technical-v1'
  AND current_identity.id IS NULL;

UPDATE model_registry_entries AS legacy
LEFT JOIN model_registry_entries AS current_identity
  ON current_identity.role = 'canary'
 AND current_identity.model_name = 'linear-candidate'
SET legacy.model_name = 'linear-candidate',
    legacy.model_version = 'linear-candidate-2026-08',
    legacy.feature_version = 'technical-1m',
    legacy.training_window = 'candidate-training-not-scheduled',
    legacy.artifact_uri = 'worker://training/linear-candidate',
    legacy.artifact_sha256 = '0000000000000000000000000000000000000000000000000000000000000000',
    legacy.training_dataset = 'worker://training/linear-candidate',
    legacy.updated_at = CURRENT_TIMESTAMP
WHERE legacy.role = 'canary'
  AND legacy.model_name = 'dl-v1'
  AND legacy.model_version = 'dl-v1.onnx-v1'
  AND current_identity.id IS NULL;
