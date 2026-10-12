# Monitor 响应协议与 DQ 衔接核验

## 对此前结论的更正

“Monitor 所有接口返回 ApiResponse”不准确。`DataFlowMonitorController` 的 overview、Kafka/Flink/ClickHouse/Redis、throughput 返回裸 Map；`MonitorController` 的 latency、DQ、sources、release-gate、suspect 和趋势返回 ApiResponse。统一解包必须兼容两类真实协议，不能靠单一 mock 推断。

此前将 `getDqSuspectEvents` 改成返回业务载荷时，没有同步修改 DQ 页面仍读取 `res.data` 的行为，导致成功响应被显示为空。页面 mock 仍包裹 data，所以单独的 API 测试和页面测试同时通过也没发现回归。

## 当前修改

- `src/features/dq/DqQuarantineWorkbenchWorkspace.vue` 直接消费 `getDqSuspectEvents` 返回的业务对象，取消重复解包。
- `src/api/monitor.js` 的解包边界拒绝非 200 业务码，不让 401/403/204 响应壳进入成功快照；保留裸 Map 支持，拒绝 null、原始值以及对象/数组结构错配。
- DQ/source 趋势允许真正的空数组；对象接口不接受数组。此处只保证外层形态，没有伪称验证所有指标字段。
- `src/views/DqQuarantineWorkbench.test.js` 的 mock 与实际 API 输出对齐。

## 新验证范围

`src/api/monitorResponse.test.js` 新增 20 个用例：六个裸 Map 接口、五个响应壳接口、两个趋势接口、受控错误码、无效载荷，以及一个真实跨层消费用例。跨层用例仅替换 Axios adapter 的网络 IO，使用真实请求拦截器、Monitor API 和 DQ 工作区，验证可疑来源与偏离值实际出现。

相关测试合计 31 个通过；此记录不等于真实后端联调或浏览器视觉验收。没有启动后端、发送通知、清理数据或修改后端文件。

完整 `npm run verify` 退出码 0：ESLint、Prettier、TypeScript 通过，106 个测试文件/567 个测试通过，Vite 生产构建成功。

## 未完成范围

Monitor 指标完整字段契约、所有工作区的权限清除策略以及其他 API 最近新增的弱类型断言仍需核验。不得仅依据返回类型注解数量或前端单元测试全绿宣告方案 A 全部完成。
