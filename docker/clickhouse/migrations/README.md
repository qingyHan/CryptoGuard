# ClickHouse 存量迁移

`docker/clickhouse/init/` 是新实例初始化目录；`docker/clickhouse/migrations/` 是需要人工审查、停写、校验和保留回滚备份的存量迁移目录。Compose 的 `clickhouse-migrator` 只执行初始化目录，不会自动重放这里的脚本。

API 启动只校验 ClickHouse 元数据。Compose 的 API、认知侧车和 Flink JobManager 等待初始化任务完成。外部 ClickHouse 需要在应用及写入作业启动前执行对应版本的初始化和存量迁移，并确认 SQL 使用的数据库与应用 JDBC 目标一致。

旧版 API 可能留下 `__legacy_*` 和 `__canonical_*` 表。发现这类表时，先对比现表和遗留表的时间范围、分区、业务键和版本，记录差异后再决定补写范围。保留已有表，禁止仅凭后缀删表。对于启动校验报告的旧引擎或缺列，用 `SHOW CREATE TABLE` 与当前初始化 DDL 比对。仅需补列时按部署迁移处理。需要改引擎、排序键或版本列时，暂停所有目标表写入者，按下述流程复核切表及回退方案。

执行前：

1. 确认目标数据库、表引擎和当前作业版本，暂停会写入目标表的 Flink 作业。
2. 在目标环境先复制/备份受影响表，并记录行数、分区数和关键业务键重复数。
3. 使用与目标 ClickHouse 版本一致的 `clickhouse-client`，显式指定单个已批准脚本：

```powershell
clickhouse-client --host <host> --database crypto_data --multiquery `
  < docker/clickhouse/migrations/20260826-dwd-event-id-dedup.sql
```

4. 执行脚本末尾的校验查询，确认 `event_id` 非空、业务键无重复、行数对账通过后再恢复写入。
5. 在观察窗口结束前不要删除 `_pre_event_id_20260826` 等备份表；回滚必须在停写状态下按脚本说明执行。

不要把整个目录挂载到初始化 migrator 中循环执行：历史迁移不是无条件幂等的，重复执行会破坏已完成的切表或版本迁移。
