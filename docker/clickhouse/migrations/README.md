# ClickHouse 发布迁移与停写维护

## 发布迁移

`docker/clickhouse/init/` 中的 SQL 由发布镜像按文件名顺序执行。每个库的 `schema_migration_history` 记录版本、SHA-256 和应用时间。重跑校验所有已应用文件，仅执行其后的新版本。已应用文件发生修改、丢失，或新增文件排在已应用版本之前时，迁移失败。新版本使用按字典序递增的 `schema-vYYYYMMDDNNNN-说明.sql`，文件名说明使用 ASCII 字母、数字和连字符。新 SQL 通过迁移器选库，并须能在部分语句已成功后重试。

Compose 使用 `CLICKHOUSE_DB` 统一选择数据库，默认 `crypto_data`。发布时构建本次迁移镜像，例如 `docker compose up -d --build`。API、认知侧车和 Flink JobManager 等待迁移完成，API 启动仅查询元数据。首次启用版本记录会把现有库带入基线，并执行一次历史 DQ 清理。升级前确认目标库和备份。若旧部署曾设置非默认 `CLICKHOUSE_DB`，原读写实际仍指向 `crypto_data`。继续使用旧库时，应在升级前恢复该配置。确需迁库时，先迁移和核验历史数据，再切换配置。

外部 ClickHouse 在启动应用前运行同一发布镜像，或使用本机客户端执行 `sh docker/clickhouse/migrate.sh docker/clickhouse/init`。设置 `CLICKHOUSE_DB`、`CLICKHOUSE_HOST` 及迁移账号。远端原生协议使用 `CLICKHOUSE_PORT`，默认 9000。TLS 连接同时设置 `CLICKHOUSE_SECURE=true` 和对应端口。账号需要目标库模式变更和记录表读写权限，目标库不存在时还需要建库权限。数据库名须和 Kubernetes 配置中的 JDBC URL、侧车 `CLICKHOUSE_DATABASE` 一致。独立训练脚本另行使用其 `CLICKHOUSE_DATABASE` 或 `--database` 参数。

ClickHouse 多语句 DDL 可能部分成功。失败后先根据日志检查目标对象，再用同一发布重试。进程被强制终止后如果留下 `schema_migration_lock`，确认无在途迁移和 mutation 后，由维护方在目标库删除该锁表，再重试。数据库变更通过新版本前滚或恢复发布前备份。回退应用时，先核对数据库相容性，保留当前迁移版本记录。

## 停写维护

升级到决策谱系迁移 `schema-v202611110002-model-decision-lineage.sql` 时，先停止旧 API 的模型推断、后验评估及模型治理流量，用当前发布的 migrator 依次应用所有未执行版本，再启动新 API。新版只向 `ads_model_signal_1m` 追加决策，`ads_model_active_decision` 从同一事实投影线上选择并保留旧 active 历史；旧 active 表不再接收应用写入。输入、决策策略和实际决策时间随信号保留，遵循原信号表的 TTL。特征修订产生独立决策，完整身份包含 `decision_id`；不要回写旧信号或把旧行补成新身份。

新版后验从决策后下一分钟开盘到目标分钟开盘计算，返回 `price_basis=NEXT_OPEN`；缺少完整窗口不编造结果。旧记录保持 `LEGACY_CLOSE`，历史列表仍可读取。评分卡按价格口径分组，线上推荐和门禁只使用新版样本，升级初期可能重新出现 `NO_DATA`。模型时间 `ts` 对新行表示实际决策时间（秒），毫秒时间另见 `decided_at`，原特征时刻见 `feature_ts`，后验入场代理时刻见 `evaluation_ts`。认知证据的来源标识改为 `ads_model_active_decision`，HTTP 路径、请求参数和原有字段保留。

回退该版本时保持模型推断、后验、评分和治理流量关闭。旧应用不识别决策维度，无法安全解释新版评分；若必须恢复这些入口，应先制定兼容的读写方案。保留新增列、排序键、视图及迁移记录；禁止重跑旧版 SQL 来缩短排序键，也不要删除新版决策。上线不需要清理历史行情或会话。

升级到模型后验版本身份迁移时，先停止旧 API 的模型评估和治理流量，运行 `schema-v202611110001-model-outcome-identity.sql` 所在发布的 migrator，再启动新 API。原表的未知版本记录保留，有归属的信号可重新评估。恢复旧 API 前应保持模型评估、评分和治理入口关闭，避免旧查询把多个版本混为同一模型样本。保留新排序键及版本记录，按数据对账结果决定回退方案。

旧版 API 可能留下 `__legacy_*` 和 `__canonical_*` 表。发现这类表时，先对比现表和遗留表的时间范围、分区、业务键和版本，记录差异后再决定补写范围。保留已有表，禁止仅凭后缀删表。对于启动校验报告的旧引擎或缺列，用 `SHOW CREATE TABLE` 与当前初始化 DDL 比对。仅需补列时按部署迁移处理。需要改引擎、排序键或版本列时，暂停所有目标表写入者，按下述流程复核切表及回退方案。

执行前：

1. 确认目标数据库、表引擎和当前作业版本，暂停所有目标表写入者和发布迁移。
2. 在目标环境先复制/备份受影响表，并记录行数、分区数和关键业务键重复数。
3. 使用与目标 ClickHouse 版本一致的 `clickhouse-client`，显式指定单个已批准脚本：

```sh
clickhouse-client --host "$CLICKHOUSE_HOST" --database "$CLICKHOUSE_DB" \
  --param_target_database="$CLICKHOUSE_DB" --multiquery \
  < docker/clickhouse/migrations/20260826-dwd-event-id-dedup.sql
```

4. 执行脚本末尾的校验查询，确认 `event_id` 非空、业务键无重复、行数对账通过后再恢复写入。
5. 在观察窗口结束前不要删除 `_pre_event_id_20260826` 等备份表；回滚必须在停写状态下按脚本说明执行。

历史停写脚本需要按目标库现状逐项审批和登记。重复执行可能破坏已完成的切表或版本迁移。
