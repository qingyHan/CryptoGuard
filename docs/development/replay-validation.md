# 回放校验 CLI 的口径与运行

`com.crypto.api.tools.ReplayValidationTool` 是独立只读 JDBC 入口，不由 Spring 调度，也不启动或提交回放作业。需在 Java 类路径中提供 API、common 及 JDBC 运行依赖。它需要 ClickHouse 查询权限与 MySQL `alert_records` 查询权限，不执行 DDL 或清理。

连接参数读取 `CLICKHOUSE_URL`、`CLICKHOUSE_USER`、`CLICKHOUSE_PASSWORD`、`MYSQL_URL`、`MYSQL_USER`、`MYSQL_PASSWORD`；同名小驼峰 CLI 参数优先。密码宜通过环境注入，避免出现在进程命令行。ClickHouse URL 应显式使用 UTC，MySQL URL 保留 UTC 配置。工具不打印连接参数。

以下是已准备好运行类路径之后的调用形式：

```text
java -cp <运行类路径> com.crypto.api.tools.ReplayValidationTool --symbol BTC-USDT --windowMinutes 120 --settleSeconds 300 --minReconciledRatio 0.98 --maxFusionCv 0.02 --maxFusionGapSeconds 5 --confirmWindowMinutes 10 --confirmThreshold 0.003 --minAlertConfirmation 0.6
```

| 参数 | 默认值 | 含义 |
|---|---|---|
| `symbol` | `BTC-USDT` | 精确交易对，不在工具中改写格式 |
| `windowMinutes` | 120 | 事件窗口长度，必须为正整数 |
| `settleSeconds` | 120 | 窗口末端距本次观察时刻的缓冲秒数，允许 0 |
| `minReconciledRatio` | 0.98 | 可识别 ODS 事件的最低已对账比例，范围 0–1 |
| `maxFusionCv` | 0.02 | 融合价格变异系数上限，非负有限数 |
| `maxFusionGapSeconds` | 5 | 融合序列内部及窗口边界的最大缺口，正整数 |
| `confirmWindowMinutes` | 10 | 告警后完整分钟 K 线的观察长度，正整数 |
| `confirmThreshold` | 0.003 | 价格继续同向移动的比例，非负有限数 |
| `minAlertConfirmation` | 0.6 | 已核验告警中的最低价格确认比例，范围 0–1 |

默认值是工具的操作起点，输出会列出本次实际采用的窗口及门槛。缓冲不证明 Kafka 或下游已经追平，需结合实际延迟选择；未知参数、缺值、重复项及非法数值直接拒绝。

## 处理去向对账

窗口为 UTC 的 `[观察时刻 − 缓冲 − 窗长, 观察时刻 − 缓冲)`。三层使用相同交易对和事件时间范围。ODS 从 `raw_json.id` 提取契约身份，DWD 使用 `event_id`，隔离层从 `raw_event_json.id` 提取身份，并同时匹配交易所和来源交易对。身份来自 `TradeEvent` 的规范序列化；历史空身份不按 `trade_id` 或内容猜测补齐。

ODS 的物理行数只表示审计写入量。对账分母为其可识别身份的去重集合，分子为同一集合中已进入 DWD 或隔离的并集。输出分别列出已接受、仅隔离、两条路径均出现、暂未观察到去向的事件；两条路径均出现可能来自不同处理尝试，按一个事件计数。原始重放及隔离重放不降低对账比例。

这不是交易所到数据库的丢失率。未进入 ODS 的成交、Kafka malformed/DLQ、ODS 边界前拒收的输入不在分母；对账也不保证价格、数量或后续 K 线完全一致。未匹配事件可能是延迟、历史身份不相容或缺失，需要另行定位。三层扫描任意发现空身份、空交易所或空来源交易对时，结论为 `UNVERIFIABLE`；没有 ODS 样本则为 `NO_DATA`。

## 融合与告警代理

融合检查报告价格的变异系数、相邻价格绝对变化及最大缺口。缺口包含窗口首尾，秒数向上取整。无数据或只有一个点无法验证稳定性；空值或非正价格为无法核验。价格波动也可能来自真实行情，因此这个门槛不等同于交易所共识或融合算法质量。

告警价格确认使用仍在兼容写入的 `kline_data` 1m 数据，读取胜出版本。分钟内触发从下一根完整分钟开始，分钟边界触发从该分钟开始；只扫描指定数量的完整分钟，排除触发前和目标窗口后的价格。窗口尚未结束标为 pending；分钟缺失、无效价格等标为无法核验。pending 和无法核验单列，不作为未命中样本塞入分母。没有告警样本也不声明通过。

告警结果是后续同向价格移动的代理，不代表真实告警准确率、因果效果或交易收益。当前不读取 canonical K 线，也不验证实时多副本行为。

## 状态、退出码与验收

每项检查返回 `PASS`、`FAIL`、`NO_DATA` 或 `UNVERIFIABLE`。全项通过退出 0；存在明确不达标项退出 1；其余不完整验收退出 2。数据库错误向调用者传播，不转换为空样本；连接按正常关闭路径释放。

单元行为由 `ReplayValidationToolTest` 固定，生产表上的身份对账、修订 K 线与时间边界由 `ReplayValidationToolIntegrationTest` 验证。CI 的 ClickHouse JDBC 门禁使用 24.11 镜像；执行须有 Docker，可单独运行：

```text
python3 tools/quality/bootstrap_mybatis_backport.py
mvn -pl crypto-api-service -Pintegration-tests -Dtest=ReplayValidationToolIntegrationTest test
```
