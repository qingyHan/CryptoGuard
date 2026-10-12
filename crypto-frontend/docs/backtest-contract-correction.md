# 回测契约复核记录

## 事实与修正

- 服务端 `crypto-api-service/src/main/java/com/crypto/api/dto/BacktestParams.java` 定义 `long startTime/endTime`（Unix 毫秒）、`initialCash` 和 `strategyParams`；没有 `initialCapital` 或顶层 `fastPeriod`。
- `BacktestRunController.createRun` 在 `initialCash == null` 时默认使用 10000，因此该字段可省略，不能为了类型检查改成必填。
- `src/features/backtest/BacktestWorkspace.vue` 已把表单 `initialCapital` 转为请求 `initialCash`。本次不改变此业务路径。
- 此前扩充的契约误接纳 `initialCapital`、字符串时间和任意顶层字段；便捷入口又使用 `Record<string, unknown>` 加强制断言绕开约束。之前“兼容两套真实载荷”的说法不成立。
- 本次统一四个创建/执行入口的参数类型，删除强制断言与宽泛索引签名，纠正旧注释。保留现有运行行为，不新增转换层。

## 验证范围

- `tests/types/backtest-api.contract.js` 直接调用四个入口：正确载荷可编译；ISO 字符串、错误资金字段、顶层策略参数、缺失时间必须产生类型错误。
- `src/api/backtest.test.js` 检查实际请求方法、URL、载荷、MACD/RSI 预设不修改原参数、两种创建响应形状、无 ID 和请求失败分支，以及策略目录读取。
- 此处是静态契约与模拟网络单元测试，不是服务端联调或运行时参数校验，也不代表整个前端已经完成严格类型迁移。JavaScript 外部调用仍须依赖服务端验证。
