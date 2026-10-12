# 预警 API 契约核验记录

## 核验范围

本轮只核验 `src/api/alert.js` 的十个预警查询/生命周期接口，不代表整个前端契约治理完成。保留 Vue、现有 API 行为和调用方式，不启动后端。

## 已纠正的问题

- `getAlerts`、`getAlertDetail` 先前直接声明业务对象，但 `src/utils/request.js` 响应拦截器返回的是后端响应壳 `response.data`，其中仍有 `code/message/data`。返回契约现为 `ApiResponse<AlertPage>`、`ApiResponse<AlertRecord>`。
- 原 `AlertActionResponse = {[key: string]: unknown}` 未表达操作差异，已删除。单条已读、解除、删除返回 `ApiResponse<null>`；批量已读/删除返回 `{total, success}`；清理过期预警返回 `{deleted, keepDays}`，均保留响应壳。
- 未读数量为 `ApiResponse<number>`。统计接口的动态字段暂保留 `Record<string, unknown>`，没有伪称完整字段覆盖。
- Axios 默认声明仍是传输层 `AxiosResponse`。预警模块只在已核对的传输边界上做一次泛型签名断言，不把默认 Axios 类型错误解释为运行时有时返回 AxiosResponse。业务接口仍调用同一个实例，没有新增传输实现。

## 依据和验证

- `crypto-api-service/src/main/java/com/crypto/api/controller/AlertController.java`：`queryAlerts`、`getAlertById`、各生命周期操作及 `getUnreadCount` 的响应定义。
- `src/utils/request.js`：响应拦截器保留统一响应壳；204/401/403 业务码交给调用方处理，其他非成功业务码拒绝 Promise。
- `src/api/alertResponse.test.js`：14 个运行时用例，使用本地 Axios adapter 替换网络，不替换请求实例或响应拦截器；覆盖十个接口、零计数、null、部分批量成功、受控状态码和业务失败。
- `tests/types/alert-api.contract.js`：直接导入 API 的编译期正反例，防止契约退化为 any 或误将业务字段放到顶层。
- 既有 `src/api/alert.test.js`：保留请求地址/方法/参数检查。

## 后续运行时修复：通知响应与权限状态

核对 `AlertNotificationRoutingService.getNotificationOverview` / `retryFailedDeliveries` 后，发现工作台 `res.data ?? res` 会将受控 401/403 响应壳当作普通快照。通知已读与失败重试也未检查受控业务码。

- 增加 `notificationResponse.js`，明确检查受控业务码，保留成功响应的 null，不将 null 回退成响应壳；该工具加入严格类型检查。
- 概览至少检查 summary 是对象；无效响应进入错误/降级态，不覆盖上一成功快照。
- 401/403（业务码或 HTTP 状态）进入 permission-denied，清除旧通知数据，作废在途查询。已读和重试动作遇到同类错误亦撤销旧数据展示。
- 通知面板在拒绝访问时隐藏指标、订阅、送达记录及重试按钮，提供明确权限提示。
- 重试响应检查 scanned/delivered 非负整数及 delivered 不大于 scanned；无效结果不提示成功。已读响应必须返回 null 数据。
- 新增工具分支测试、面板权限测试，扩展工作台回归场景；没有修改后端或执行真实通知重投。

此处是运行时状态治理，不宣称已严格校验概览全部嵌套字段，也不代表完成所有工作台的权限治理。

本次状态修复后 `npm run verify` 最终退出码为 0：ESLint、Prettier、TypeScript 契约检查通过，103 个测试文件/544 个测试通过，Vite 生产构建成功。此前契约核验阶段为 102 个文件/532 个测试。本地测试结果不改变以下未完成范围。

## 明确未完成

- 通知概览完整嵌套结构、规则全部可空字段等契约仍待细化；不能把当前外层返回类型等同于完整字段校验。
- 其他模块最近新增的返回注解需要继续对照控制器、解包行为和真实调用方审查，不能凭类型检查通过认定可靠。
- 本轮没有浏览器端视觉验收、后端联调或生产验证；本地 adapter 测试不等于真实服务器集成测试。
