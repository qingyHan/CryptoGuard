# Model Rollback Drill Report

- Generated At: 2026-05-02T11:34:51.3763260Z
- Started At: 2026-05-02T11:34:51.3292490Z
- Success: True
- DryRun: True
- BaseUrl: http://localhost:8080/api/v2/analysis
- Symbol: BTC-USDT
- Model: signal-model-rollback-drill
- Champion: drill-champion-v1
- Challenger: drill-challenger-v1
- Artifact: E:\desktop\crypto\crypto-api-service\src\main\resources\models\signal_model.onnx
- Artifact SHA256: d74f6ef700f883f4c75718d1d9a74e8de960eeed556a00a0fa73e79c3ae5fa97

## State Transitions

| Step | Endpoint | Model Version | Status |
| --- | --- | --- | --- |
| register champion | /model/registry/register | drill-champion-v1 | DRY_RUN |
| register challenger | /model/registry/register | drill-challenger-v1 | DRY_RUN |
| approve challenger | /model/registry/approve | drill-challenger-v1 | DRY_RUN |
| promote challenger | /model/registry/promote | drill-challenger-v1 | DRY_RUN |
| rollback champion | /model/registry/rollback | drill-champion-v1 | DRY_RUN |

## Audit Evidence

Dry-run mode records the planned command sequence only. Run without -DryRun against an authenticated API to capture registry audit records.
