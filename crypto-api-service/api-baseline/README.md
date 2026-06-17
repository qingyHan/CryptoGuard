# OpenAPI 契约基线（按域）

CI 的契约 diff 门禁以本目录文件为 **base**，以 `*OpenApiContractTest` 在
`target/openapi-<domain>-head.json` 生成的当前代码快照为 **head**，
用 `tools/api/openapi_diff.py --fail-on-risky` 拦截破坏性变更。

| 基线文件 | 生成测试 |
| --- | --- |
| openapi-market-baseline.json | MarketOpenApiContractTest |
| openapi-analysis-baseline.json | AnalysisOpenApiContractTest |
| openapi-backtests-baseline.json | BacktestsOpenApiContractTest |
| openapi-paper-trading-baseline.json | PaperTradingOpenApiContractTest |
| openapi-cognition-baseline.json | CognitionOpenApiContractTest |
| openapi-monitor-baseline.json | MonitorOpenApiContractTest |

## 刷新基线（仅在"有意的契约变更"评审通过后执行）

```bash
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home \
  mvn -pl crypto-api-service test -Dtest='*OpenApiContractTest' \
  -Dsurefire.failIfNoSpecifiedTests=false

for d in market analysis backtests paper-trading cognition monitor; do
  cp crypto-api-service/target/openapi-$d-head.json \
     crypto-api-service/api-baseline/openapi-$d-baseline.json
done
```

把基线变更与触发它的代码变更放进**同一个提交**，diff 即契约变更评审记录。

> 历史：基线曾位于 `plandoc/api/assets/openapi-current.json`（整库单文件快照），
> 但 `plandoc/` 被 .gitignore 忽略导致 CI 在干净 checkout 上必挂，且该快照
> 滞留了 99 条已移除的 /api/v2 路径。2026-06-11 起改为按域基线并纳入版本控制。
