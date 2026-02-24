# Project Completion Checklist

Last updated: 2026-02-23
Legend: [x] Done, [ ] Pending

## Phase 0 - Stabilization
- [x] SecurityConfig: remove blanket permitAll and enable JWT-protected routes
- [x] Backtest contract alignment between frontend and backend
- [x] Alert statistics wired to mapper SQL
- [x] Market/Dashboard removed direct exchange calls, use API v2
- [x] Minimal CI pipeline (backend compile + frontend build)
- [x] Monitoring baseline via Redis/Kafka/Flink metrics and DQ trend persistence

## Phase 1 - Data Fusion
- [x] Binance and Bybit connectors integrated in collector
- [x] Symbol mapping center (instrument_dim + API + collector client)
- [x] Trade event standardization (TradeEventV2 type added)
- [x] Fusion pricing (weighted median + DQ score + source failover)
- [x] Fused price/spread endpoints and source transparency
- [x] DQ metrics persistence to ClickHouse (ads_dq_metrics_1m)

## Phase 2 - Auth and Multi-tenant
- [x] MySQL tables: users, roles, user_roles, tenants, refresh_tokens
- [x] Auth endpoints: /api/v2/auth/login|refresh|logout|me
- [x] RBAC + tenant isolation in alerts/backtests/strategies
- [x] API audit logging interceptor
- [x] Frontend login flow and route guard

## Phase 3 - Backtest and Analysis Upgrade
- [x] Backtest fee/slippage/position sizing model
- [x] Backtest run_id persistence and tags
- [x] Backtest data source support (KLINE and TRADE with aggregation)
- [x] Backtest data versioning tag
- [x] Event-driven backtest engine with tick-level execution
- [x] Attribution analysis endpoints and UI
- [x] Full reproducibility audit (data snapshot + params + code version)

## Phase 4 - Visualization and Intelligence
- [x] Research console UI upgrade (multi-panel analytics)
- [x] Anomaly detection 2.0 (EWMA/CUSUM) with dashboard
- [x] DL inference pipeline with canary release and drift monitoring

## Data Layer and Governance
- [x] ClickHouse ODS/DWD/DWS/ADS tables created
- [x] Lakehouse archive (ODS/DWD JSONL) and replay tool
- [x] Iceberg/Parquet production-grade Lakehouse integration
- [x] Data replay validation suite (alert accuracy and fusion stability)

## Observability and Release
- [x] DQ metrics and latency metrics in Redis
- [x] Monitor v2 endpoints for latency and DQ trend
- [x] Real ClickHouse table size and write-rate collection
- [x] Flink checkpoint and parallelism metrics from REST API
- [x] GitOps deployment manifests (K8s dev/stage/prod)

## Engineering Baseline
- [x] Backend unit test template
- [x] Frontend contract test template
- [x] Expand automated tests for fusion, auth, and backtest

## Newly Discovered Issues
- [x] Sass legacy JS API warnings during frontend build
- [x] Replace remaining placeholder values in DataFlowMonitorController
- [x] Docker runtime used stale images not matching source; rebuilt and verified `/api/v2/*`
- [x] Collector symbol mapping URL invalid in container (`localhost`); switched to service DNS
- [x] Binance global endpoint blocked in current region; added primary/fallback endpoint strategy
- [x] MySQL schema init script had incompatible `ADD COLUMN IF NOT EXISTS`; migrated to idempotent procedure-based DDL
- [x] Added `mysql-migrator` service to apply schema upgrades on existing MySQL volumes
- [x] API Redis serializer aligned with collector to restore fused/source real-time data fidelity
- [x] Added `spring-boot-starter-validation` to remove runtime Bean Validation provider warnings
- [x] Frontend lint baseline added (`.eslintrc.cjs`, `.eslintignore`) and zero-error lint achieved
- [x] Binance source coverage validated in runtime regression (`BTC-USDT` fused payload includes `okx/binance/bybit` three sources)
- [x] Fixed Flink 2.0 runtime type-erasure failure in `KlineAggregationJob` and revalidated auto-submit workflow (`flink-job-submitter` + `/api/v2/monitor/pipeline=HEALTHY`)
- [x] Added source-health observability (`/api/v2/monitor/sources`) with per-symbol coverage/degradation aggregation and dashboard integration
- [x] Added stale-source auto-reconnect policy in collector monitor loop (`okx/binance/bybit` based on `monitor:source:last_seen:*`)
- [x] Added ClickHouse schema bootstrap in API startup for existing volumes (ODS/DWD/DWS/ADS auto `CREATE IF NOT EXISTS`)
- [x] Fixed `dws_kline_1m` partition DDL expression incompatibility (`toYYYYMM(open_time)`)
- [x] Fixed model-feature query SQL compatibility in ClickHouse (aggregate alias conflict and interval query compatibility)
- [x] Fixed source-health boundary misclassification (`2/3` coverage now healthy via threshold/epsilon tuning)
- [x] Upgraded source-health to dynamic expected-source mode (per-symbol expected source set, coverage mode metadata, DQ missing-rate aligned)
- [x] Added real feature snapshot pipeline (`kline_data -> RSI/MACD/trend -> ads_feature_snapshot_1m`) and model signal linkage
- [x] Added technical feature calculator unit tests (`TechnicalFeatureCalculatorTest`)
- [x] Added model-signal dedup guard (`symbol + model + ts`) to prevent repeated inference writes
- [x] Flink deserialization hardened: drop malformed/non-JSON payloads without exception amplification
- [x] Flink jobs now guard `null` records before `isValid` filters to avoid NPE-triggered task failures
- [x] Kline/Anomaly/Volume/TradeIngest jobs support configurable Kafka start offsets and default to `latest`
- [x] Disabled high-volume stdout printing in Flink jobs by default (`debug.print.enabled=false`)
- [x] Reworked `flink-job-submitter` to idempotent mode (skip submit when active job instance already exists)
- [x] Stress script default topic switched to isolated `crypto-trades-stress` to avoid polluting production topic
- [x] Added user-level symbol preference model + API (`/api/v2/user/preferences/symbols`) for personalized symbol selection
- [x] Added admin candidate-symbol pool endpoint (`/api/symbol-config/candidates`) from `instrument_dim`
- [x] Symbol management UI supports quick-add from candidate symbol pool (exchange-aware)
- [x] Frontend pages switched from hardcoded symbols to user preferences (`Market/Analysis/Backtest/Dashboard/Alerts/Strategies`)
- [x] Frontend role guard added: only `ROLE_ADMIN` can access symbol management
- [x] Backend strategy symbol validation hardened: only collectable symbol pool (or `*`) allowed, with symbol normalization/dedup
- [x] Added backend unit tests for strategy symbol validation and normalization (`StrategyServiceImplTest`)
- [x] Added backend unit tests for user symbol preference normalization/default fallback (`UserSymbolPreferenceServiceTest`)
- [x] Fixed `UserSymbolPreferenceService` immutable-list sort risk via defensive copy
- [x] Admin candidate pool management enhanced: quote/keyword/source-count filtering + batch import + candidate enable/disable switch
- [x] Added user custom symbol onboarding API (`/api/v2/user/preferences/symbols/custom`) with normalization + mapping validation + auto pool onboarding
- [x] Added user quote-currency discovery API (`/api/v2/user/preferences/symbols/quote-currencies`) for custom symbol UX
- [x] Runtime RBAC regression validated (`ROLE_USER` forbidden on `/api/symbol-config/*`, while user custom add remains available)
- [x] Runtime data regression validated (fused price/source health/pipeline all return real-time values)
- [x] Frontend docker publish port adjusted to `38000:80` to avoid host policy conflict on `3000/13000`
- [x] Frontend request interceptor now rejects non-200 business codes to prevent false-success UI states (e.g. custom symbol validation failure)
- [x] Added multi-quote seed mappings (`USDC`) in `instrument_dim` and validated end-to-end custom add flow (`BTCUSDC -> BTC-USDC`)
- [x] Frontend preference dialog enforces backend `maxSelectable` before submit/add to avoid post-submit rollback errors
- [x] Fixed OKX reconnect storm risk by adding heartbeat keepalive and centralizing reconnect ownership in `DataCollectorService`
- [x] Removed collector SLF4J multi-binding warning by excluding `slf4j-reload4j` from `hadoop-common`
- [x] Root-cause fixed for host disk-full installer failures: full Docker data purge + `DockerDesktopWSL` VHD reclamation
- [x] Added Kafka retention guardrails in `docker-compose.yml` to reduce future WSL VHD bloat risk

## Open Optimization Backlog
- [x] Flink shade dependency overlap warnings cleanup and package behavior stabilization (`-shaded` artifact + compose submit path update)
- [x] End-to-end stress test report (`5k-20k msg/s`) with latency/loss/backpressure evidence (`deploy/scripts/Run-KafkaStress.ps1`, `document/other/stress-test-report-20260216-143205.md`)
- [x] Fault-injection drills (Kafka partition fault proxy, ClickHouse write jitter, Redis disconnect) with rollback runbook (`deploy/scripts/Run-FaultInjectionDrill.ps1`, `document/other/fault-drill-report-20260216-150347.md`, `document/other/fault-injection-runbook.md`)
- [x] Re-run runtime regression after local Docker Engine recovery (`docker compose ps` healthy + auth/market/monitor/customization flows verified)
- [x] Add backend integration tests for user symbol preference CRUD and symbol candidate endpoint permissions (`UserPreferenceAndSymbolConfigIntegrationTest`)
- [x] Add frontend E2E for role-based route guard + symbol preference persistence (`tests/e2e/auth-and-preference.spec.js`, Playwright)
- [x] Optimize frontend vendor chunk size with route-level lazy loading and manual chunk strategy (`main.js` global heavy registration removal + `vite.config.js` manual chunks)
- [x] Resolve Mockito dynamic-agent warning in JDK 21+ test runs (Surefire `-javaagent` configuration)
- [x] Storage governance core landed: MySQL lifecycle tables (`data_retention_policies`, `lifecycle_job_runs`, `storage_usage_snapshots`) + seeded default retention policies
- [x] Admin storage/lifecycle API landed: `/api/v2/admin/storage/overview`, `/api/v2/admin/storage/usage/trend`, `/api/v2/admin/lifecycle/policies`, `/api/v2/admin/lifecycle/jobs/*`
- [x] Storage governance scheduler landed: nightly auto lifecycle run + periodic storage snapshot
- [x] ROLE_OPS introduced and wired in auth bootstrap + security authorization matrix
- [x] Admin symbol catalog API v2 landed: `/api/v2/admin/symbols/catalog|validate|sync`
- [x] User symbol API v2 landed: `/api/v2/user/symbols` (GET/PUT), frontend switched to this path
- [x] Added exchange symbol sync service (OKX/Binance/Bybit) with upsert to `instrument_dim`
- [x] Added storage governance frontend page (`/storage-governance`) with role gate (`ROLE_ADMIN`/`ROLE_OPS`)
- [x] Added DockerDesktopWSL governance scripts: `deploy/scripts/Collect-DockerDesktopWslUsage.ps1`, `deploy/scripts/Run-DockerSafeCleanup.ps1`
- [x] Regression verified: backend compile + `crypto-api-service` tests + frontend lint/build all pass
- [x] Added deterministic Kafka topic bootstrap service (`kafka-topic-init`) and wired Flink/API/collector dependencies to remove startup race
- [x] Added Docker log rotation guardrail (`json-file` max-size/max-file) to control long-run WSL disk growth
- [x] Runtime redeploy and regression verified: `/api/v2/monitor/pipeline` stable `HEALTHY` and no `UnknownTopicOrPartitionException` in current JobManager logs
- [x] Added custom Flink runtime image patch (`docker/flink/Dockerfile`) to remove invalid `jdk.compiler` exports from `/opt/flink/conf/config.yaml` and eliminate noisy startup warnings
- [x] Source health status now uses ratio-aware classification (`degradedRatio<=5%` + global coverage threshold => `HEALTHY`) with `statusReason` for explainability
- [x] Fixed collector runtime `NoClassDefFoundError(TradeEventV2)` by module-coupled clean rebuild and image refresh (`crypto-common` + `crypto-collector`)
- [x] Runtime smoke revalidation passed on live Docker: `actuator/health`, `/api/v2/monitor/pipeline`, `/api/v2/monitor/sources`, `Flink /jobs/overview`, and auth/admin protected endpoints
- [x] Replaced deprecated `@MockBean` with `@MockitoBean` in API integration tests to remove Spring Boot 3.5 deprecation warnings
- [x] Docker/WSL storage deep audit rerun: image/container/volume/build-cache and `dockerWslBytes` persisted to `deploy/reports/docker-storage-latest.json`
- [x] Fixed storage governance datasource routing: added explicit `mysqlJdbcTemplate` and qualified ClickHouse templates to eliminate `mysqlBytes=0` false data in `/api/v2/admin/storage/overview`
- [x] Alert persistence idempotency hardened: duplicate `alert_id` no longer throws noisy `DuplicateKeyException` in Kafka consumer path
- [x] Added `AlertServiceImplTest` to cover duplicate-key ignore behavior and normal insert path
- [x] ClickHouse datasource startup resilience improved: disabled fail-fast pool initialization to avoid API boot crash on transient dependency DNS/startup jitter
- [x] Runtime recovery revalidated after API rebuild: restarted Flink trio and confirmed `/api/v2/monitor/pipeline` returns `HEALTHY`
- [x] Executed safe Docker cleanup (`Run-DockerSafeCleanup.ps1 -ConfirmAll`) and refreshed storage report: container/image/build-cache reclaimed; note that VHD physical file shrink requires explicit compact step

## New Findings (2026-02-23)
- [x] Security warning cleaned: removed redundant custom `AuthenticationProvider` wiring in `SecurityConfig`, using standard UserDetailsService + PasswordEncoder path
- [x] Test classpath `org.json.JSONObject` duplicate warning cleaned: excluded `org.json:json` from API module Jedis dependency
- [x] Source health noisy alert (small tail degrade -> whole system DEGRADED) mitigated by ratio-aware status policy and `statusReason`
- [x] Binance symbol-level coverage region issue mitigated: collector added symbol-level endpoint penalty/backoff + availability suppression, API sync merged multi-region Binance endpoints (`api.binance.com|api.binance.us|data-api.binance.vision`)
- [x] Source stale 判定从“源级全局心跳兜底”改为“符号级优先 + 缺失即stale”，避免单一热门币对掩盖长尾币对不可用问题
- [x] Expected-source 口径修正为“按符号配置能力集”而非“全源兜底”，显著降低长尾覆盖率误报（运行态 `avgExpectedSources` 明显下降）
- [x] DockerDesktopWSL 审计脚本增强：支持 `DockerDesktopWSL/docker-desktop` 探测与 `E:\\WSL\\DockerDesktopWSL\\disk\\docker_data.vhdx` 路径，容量未知场景不再伪造 `usageRate=100%`
- [x] 存储风险阈值增强：新增默认字节阈值（WARN=80GB、CRITICAL=100GB），在总容量未知时仍可触发有效风险级别
- [x] 运行态复验通过：`/api/v2/monitor/sources` 已恢复 `HEALTHY`（`degradedRatio≈2.17%`，`statusReason=minor-degraded-ratio`），`pipeline=HEALTHY`，`admin symbols sync` 与 `storage overview` 均可用
- [x] 非 `USDT` 默认映射覆盖扩展至 `USDC/BTC/ETH`（OKX/Binance/Bybit），并增加启动时幂等补种器，兼容已有 MySQL 数据卷
- [x] 用户交易对偏好规范化增强：`/api/v2/user/symbols` 更新链路支持 `BTCUSDC/ETHBTC` 等非 `USDT` 无分隔输入
- [x] 市场页自定义交易对 UX 增强：输入提示与本地符号规范化支持 `USDT/USDC/BTC/ETH` 多计价
- [x] 前端 E2E 扩展并通过：新增 BTC 计价自定义交易对流程，`auth-and-preference` 用例全通过（4/4）
- [x] Kafka 吞吐监控口径修复：`messagesPerSecond` 改为“真实增量消息数 / 时间窗口”，不再使用固定 100 条估算
- [x] 监控状态语义修复：Kafka 新增消息新鲜度判定（`lastMessageAgeMs` + stale 降级），pipeline 总状态新增 `DEGRADED` 分支，避免将异常误报为 `STARTING`
- [x] Docker 安全清理再次执行并复采：`buildCache` 由 `~3.24GB` 降至 `~2.08GB`，存储报告已更新（`deploy/reports/docker-storage-latest.json`）
- [x] 新增 DockerDesktopWSL VHD 压缩脚本并接入安全清理流程可选开关（`Compact-DockerDesktopWslVhd.ps1`，`Run-DockerSafeCleanup.ps1 -CompactWslVhd`）
- [x] 前端时间格式统一：新增 `src/utils/datetime.js`，支持后端数组时间/时间戳/ISO 统一解析，`Layout/Dashboard/Market/Analysis/Backtest/Storage/Alerts/Strategies/SymbolManagement` 全量接入
- [x] 前端布局细节优化：`Layout/Market/Analysis/Storage` 头部与工具栏补齐响应式换行/间距规则，提升窄屏可用性与信息可读性
- [x] 运行态复验（含前端重建镜像）通过：`crypto-frontend` healthy，`http://localhost:38000` 返回 200，`/api/v2/monitor/pipeline=HEALTHY`
