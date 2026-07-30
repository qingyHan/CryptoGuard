package com.crypto.api.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.CognitionKpiQueryRequest;
import com.crypto.api.dto.cognition.DqDiagnoseRequest;
import com.crypto.api.dto.cognition.DqDiagnoseResponse;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.KpiEventService;
import com.crypto.api.service.CognitionKpiQueryService;
import com.crypto.api.service.DqDiagnosisService;
import com.crypto.api.cognition.outbound.CognitionPyClient;
import com.crypto.api.cognition.routing.CognitionRouteOwnership;
import com.crypto.api.security.CurrentUserContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.crypto.cognition.cep.CepRuleCompiler;
import com.crypto.cognition.cep.CepRuleDryRunService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.logging.CognitionKpiResponse;
import com.crypto.cognition.logging.FeedbackLogger;
import com.crypto.cognition.logging.FeedbackRequest;
import com.crypto.cognition.sandbox.CounterfactualReplayService;
import com.crypto.cognition.sandbox.ReplayShareService;
import com.crypto.cognition.why.WhyEngineService;
import com.crypto.cognition.why.model.WhyResponse;
import com.crypto.common.entity.AlertRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;


import com.crypto.cognition.ops.OpsCopilotService;
import com.crypto.api.service.UserDashboardService;
import com.crypto.api.entity.UserDashboardEntity;
import com.crypto.cognition.ops.FlinkScalingAdvisor;
import com.crypto.cognition.report.MonthlyReviewService;
import java.util.Optional;

/**
 * 认知层因果推断与主动协作控制器
 * <p>
 * 提供认知追因服务 REST API 接口，并全面升级支持多轮主动协作会话、NL 规则编译、
 * 历史 Dry-run 诊断沙箱以及反事实 (What-If) 指标轨迹对比回放。
 * </p>
 *
 * @author Qingyang Han
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@RestController
@RequestMapping("/api/cognition")
@SuppressWarnings("deprecation") // 路由所有权表仍需引用待退役的 Java 降级实现。
public class CognitionController {

    private final WhyEngineService whyEngineService;
    private final AlertService alertService;
    private final AlertRecordMapper alertRecordMapper;
    private final ObjectMapper objectMapper;
    private final FeedbackLogger feedbackLogger;
    private final CognitionKpiQueryService cognitionKpiQueryService;
    private final KpiEventService kpiEventService;

    // Java Agent 与会话存储已退役，对话请求统一转发到 Python Sidecar。
    private final CognitionPyClient cognitionPyClient;
    private final CepRuleCompiler cepRuleCompiler;
    private final CepRuleDryRunService cepRuleDryRunService;
    private final CounterfactualReplayService counterfactualReplayService;
    private final ReplayShareService replayShareService;
    private final DqDiagnosisService dqDiagnosisService;

    // Java 持有运行态证据、用户看板和确定性扩缩容策略。
    private final OpsCopilotService opsCopilotService;
    private final UserDashboardService userDashboardService;
    private final FlinkScalingAdvisor flinkScalingAdvisor;
    private final MonthlyReviewService monthlyReviewService;

    @Autowired
    public CognitionController(
            WhyEngineService whyEngineService,
            AlertService alertService,
            AlertRecordMapper alertRecordMapper,
            ObjectMapper objectMapper,
            FeedbackLogger feedbackLogger,
            CognitionKpiQueryService cognitionKpiQueryService,
            KpiEventService kpiEventService,
            CognitionPyClient cognitionPyClient,
            CepRuleCompiler cepRuleCompiler,
            CepRuleDryRunService cepRuleDryRunService,
            CounterfactualReplayService counterfactualReplayService,
            ReplayShareService replayShareService,
            DqDiagnosisService dqDiagnosisService,
            @Autowired(required = false) OpsCopilotService opsCopilotService,
            @Autowired(required = false) UserDashboardService userDashboardService,
            @Autowired(required = false) FlinkScalingAdvisor flinkScalingAdvisor,
            MonthlyReviewService monthlyReviewService) {
        this.whyEngineService = whyEngineService;
        this.alertService = alertService;
        this.alertRecordMapper = alertRecordMapper;
        this.objectMapper = objectMapper;
        this.feedbackLogger = feedbackLogger;
        this.cognitionKpiQueryService = cognitionKpiQueryService;
        this.kpiEventService = kpiEventService;
        this.cognitionPyClient = cognitionPyClient;
        this.cepRuleCompiler = cepRuleCompiler;
        this.cepRuleDryRunService = cepRuleDryRunService;
        this.counterfactualReplayService = counterfactualReplayService;
        this.replayShareService = replayShareService;
        this.dqDiagnosisService = dqDiagnosisService;
        this.opsCopilotService = opsCopilotService;
        this.userDashboardService = userDashboardService;
        this.flinkScalingAdvisor = flinkScalingAdvisor;
        this.monthlyReviewService = monthlyReviewService;
    }

    /**
     * 对指定预警记录执行 Why-Engine 深度追因分析并返回结构化因果叙事结果。
     */
    @GetMapping("/why/{alertId}")
    public ApiResponse<WhyResponse> getWhyAnalysis(@PathVariable("alertId") String alertId) {
        log.info("接收到 Why-Engine 追因分析请求，alertId={}", alertId);

        AlertRecord alert = null;
        try {
            Long id = Long.parseLong(alertId);
            alert = alertService.getAlertById(id);
        } catch (NumberFormatException e) {
            AlertRecordPO po = alertRecordMapper.selectOne(
                    new LambdaQueryWrapper<AlertRecordPO>().eq(AlertRecordPO::getAlertId, alertId)
            );
            if (po != null) {
                alert = po.toDTO();
            }
        }

        if (alert == null) {
            log.warn("未找到对应的预警记录，alertId={}", alertId);
            throw BusinessException.notFound("预警记录");
        }

        String payloadJson = "";
        try {
            payloadJson = objectMapper.writeValueAsString(alert.getMetadata());
        } catch (Exception e) {
            log.warn("序列化预警元数据失败: reason={}", exceptionType(e));
        }

        MarketEvent trigger = MarketEvent.builder()
                .eventId(alert.getAlertId())
                .eventType(alert.getAlertType() != null ? alert.getAlertType().name() : "ALERT")
                .symbol(alert.getSymbol())
                .triggerTime(alert.getTriggerTime() != null ? alert.getTriggerTime() : LocalDateTime.now())
                .message(alert.getMessage())
                .payloadJson(payloadJson)
                .build();

        WhyResponse whyResponse = whyEngineService.analyze(trigger);

        if (whyResponse != null && whyResponse.getSummary() != null) {
            try {
                alertService.updateAlertExplanation(alert.getId(), whyResponse.getSummary());
            } catch (Exception e) {
                log.error("异步更新预警归因解释失败: reason={}", exceptionType(e));
            }
        }

        return ApiResponse.success(whyResponse);
    }

    /**
     * 上报风控决策反馈埋点日志。
     */
    @PostMapping("/feedback")
    @com.crypto.cognition.logging.RecordDecision(actionType = "SIGNAL_VERDICT")
    public ApiResponse<Void> submitFeedback(@RequestBody FeedbackRequest request) {
        log.info("接收到风控决策反馈上报请求: alertId={}, action={}", request.getAlertId(), request.getDecisionAction());
        feedbackLogger.logFeedbackAsync(request);
        return ApiResponse.success(null);
    }

    /**
     * 获取追因决策的 KPI 指标报告（包括中位决策耗时 MTTD）。
     */
    @GetMapping("/kpi")
    public ApiResponse<CognitionKpiResponse> getKpiReport(
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String paperTradingFeedMode,
            @RequestParam(required = false) String paperTradingSignalSource,
            @RequestParam(required = false) String paperTradingStrategyType,
            @RequestParam(required = false) String paperTradingInterval,
            @RequestParam(required = false) String paperTradingAccountId,
            @RequestParam(required = false) String decisionQualityOutcomeHorizonMinutes,
            @RequestParam(required = false) String decisionQualityLookbackHours,
            @RequestParam(required = false) String decisionQualityWindowAnchor,
            @RequestParam(required = false) String decisionQualitySignalSource,
            @RequestParam(required = false) String decisionQualityStrategyType,
            @RequestParam(required = false) String decisionQualityInterval,
            @RequestParam(required = false) String decisionQualityAccountId) {
        log.info("接收到获取追因决策 KPI 指标报告请求");
        return ApiResponse.success(cognitionKpiQueryService.query(new CognitionKpiQueryRequest(
                symbol,
                new CognitionKpiQueryRequest.PaperTradingFilters(
                        paperTradingFeedMode,
                        paperTradingSignalSource,
                        paperTradingStrategyType,
                        paperTradingInterval,
                        paperTradingAccountId),
                new CognitionKpiQueryRequest.DecisionQualityFilters(
                        decisionQualityOutcomeHorizonMinutes,
                        decisionQualityLookbackHours,
                        decisionQualityWindowAnchor,
                        decisionQualitySignalSource,
                        decisionQualityStrategyType,
                        decisionQualityInterval,
                        decisionQualityAccountId)
        )));
    }

    public ApiResponse<CognitionKpiResponse> getKpiReport() {
        return ApiResponse.success(cognitionKpiQueryService.query(CognitionKpiQueryRequest.empty()));
    }

    /**
     * [卡 1.10] 接收前端 KPI 事件埋点（alert_view / alert_action / evidence_drilldown 等）。
     * <p>
     * 设计目标：以最低代价收集"用户从看到告警 → 完成决策"全生命周期的耗时分布，
     * 为退出门指标"告警→决策耗时下降 ≥ 30%"提供基线数据。
     * </p>
     * <p>
     * 表 {@code cog_kpi_event}（DDL 详见 docker/clickhouse/init/20-layered-schema.sql）
     * 已存在则直接写入；不存在时降级为仅日志记录（不阻断主流程）。
     * </p>
     */
    @PostMapping("/kpi/event")
    public ApiResponse<Void> trackKpiEvent(@RequestBody KpiEventRequest request) {
        if (request == null || request.getEventType() == null || request.getEventType().isBlank()) {
            return ApiResponse.success(null);
        }
        try {
            kpiEventService.recordRawEvent(
                    request.getEventType(),
                    request.getAlertId(),
                    request.getSymbol(),
                    request.getLatencyMs(),
                    request.getClientTs(),
                    request.getExtra()
            );
        } catch (Exception e) {
            log.info("KPI 事件埋点写入失败，已降级为不阻断主流程: type={} alertId={} symbol={} reason={}",
                    request.getEventType(), request.getAlertId(), request.getSymbol(), e.getClass().getSimpleName());
        }
        return ApiResponse.success(null);
    }

    /** [卡 1.10] KPI 事件埋点 DTO，与前端 trackKpiEvent payload 对齐。 */
    @Data
    public static class KpiEventRequest {
        private String eventType;
        private String alertId;
        private String symbol;
        private Long latencyMs;
        private Long clientTs;
        private String extra;
    }

    // ══════════════════════════════════════════════════════════
    // 多轮对话与会话管理由 Java 公共门面转发到 Python Sidecar。
    // ══════════════════════════════════════════════════════════

    @Data
    public static class ChatRequest {
        private String sessionId;
        private String symbol;
        private String message;
    }

    /**
     * 发起多轮智能对话（执行 ReAct 闭环思考行动观察循环，返回推理过程及答案）
     */
    @PostMapping("/chat")
    public ApiResponse<JsonNode> runChatSession(@RequestBody ChatRequest request) {
        if (request.getMessage() == null || request.getMessage().isBlank()) {
            return ApiResponse.error(400, "对话内容 message 不能为空");
        }
        Long userId = CurrentUserContext.userIdOrNull();
        Map<String, Object> payload = new HashMap<>(4);
        payload.put("sessionId", request.getSessionId());
        payload.put("symbol", request.getSymbol() != null ? request.getSymbol() : "BTC-USDT");
        payload.put("query", request.getMessage());
        payload.put("userId", userId);
        return forwardToPy(() -> cognitionPyClient.post(pythonPath("/api/cognition/chat"), payload), "对话");
    }

    /**
     * 获取当前登录用户的历史会话列表（按 userId 隔离，转发 Python Sidecar）。
     */
    @GetMapping("/chat/sessions")
    public ApiResponse<JsonNode> listSessions() {
        String q = userIdQuery();
        return forwardToPy(() -> cognitionPyClient.get(pythonPath("/api/cognition/chat/sessions") + q), "会话列表");
    }

    /**
     * 获取指定会话的历史对话详情（按 userId 校验归属，转发 Python Sidecar）。
     */
    @GetMapping("/chat/sessions/{sessionId}/messages")
    public ApiResponse<JsonNode> getSessionMessages(@PathVariable("sessionId") String sessionId) {
        String q = userIdQuery();
        return forwardToPy(
                () -> cognitionPyClient.get(
                        pythonPath("/api/cognition/chat/sessions/{sessionId}/messages",
                                Map.of("sessionId", sessionId)) + q),
                "会话消息");
    }

    /**
     * 级联删除指定会话及其关联消息/步骤（按 userId 校验归属，转发 Python Sidecar）。
     */
    @DeleteMapping("/chat/sessions/{sessionId}")
    public ApiResponse<JsonNode> deleteSession(@PathVariable("sessionId") String sessionId) {
        String q = userIdQuery();
        return forwardToPy(
                () -> cognitionPyClient.delete(pythonPath("/api/cognition/chat/sessions/{sessionId}",
                        Map.of("sessionId", sessionId)) + q),
                "删除会话");
    }

    private static String pythonPath(String javaPath) {
        return CognitionRouteOwnership.require(javaPath).pythonPath();
    }

    private static String pythonPath(String javaPath, Map<String, String> pathVariables) {
        return CognitionRouteOwnership.require(javaPath).pythonPath(pathVariables);
    }

    /** 当前登录用户 id 的查询串（?userId=N）；匿名/无登录态时返回空串。 */
    private String userIdQuery() {
        Long userId = CurrentUserContext.userIdOrNull();
        return userId == null ? "" : "?userId=" + userId;
    }

    /** 统一的 Python Sidecar 转发包装：异常 → 503，成功 → 统一 ApiResponse。 */
    private ApiResponse<JsonNode> forwardToPy(PyCall call, String action) {
        try {
            return ApiResponse.success(call.execute());
        } catch (CognitionPyClient.CognitionPyException e) {
            log.error("Python 认知 Sidecar [{}] 调用失败: status={}, reason={}",
                    action, e.getStatusCode(), exceptionType(e));
            return ApiResponse.error(503, "认知服务暂不可用，请稍后重试");
        }
    }

    @FunctionalInterface
    private interface PyCall {
        JsonNode execute() throws CognitionPyClient.CognitionPyException;
    }

    // ══════════════════════════════════════════════════════════
    // CEP 编译、受限 dry-run 与反事实敏感性分析接口。
    // ══════════════════════════════════════════════════════════

    @Data
    public static class CepCompileRequest {
        private String symbol;
        private String rule;
    }

    /**
     * 自然语言规则编译接口：将自然语言编译为 Flink CEP JSON IR，带 24h 滑窗硬防爆栏
     */
    @PostMapping("/cep/compile")
    @com.crypto.cognition.logging.RecordDecision(actionType = "CEP_CHANGE")
    public ApiResponse<String> compileCepRule(@RequestBody CepCompileRequest request) {
        String symbol = request.getSymbol() != null ? request.getSymbol() : "BTCUSDT";
        log.info("自然语言规则编译请求: symbol={}, rule='{}'", symbol, request.getRule());
        String compiledJson = cepRuleCompiler.compile(request.getRule(), symbol);
        return ApiResponse.success(compiledJson);
    }

    @Data
    public static class CepDryRunRequest {
        private String compiledRuleJson;
    }

    /**
     * 对实际可观测 K 线窗口执行受限的 1–2 步确定性 CEP 近似评估。
     */
    @PostMapping("/cep/dryrun")
    public ApiResponse<CepRuleDryRunService.CepDryRunResult> dryRunCepRule(@RequestBody CepDryRunRequest request) {
        log.info("规则 Dry-run 诊断回放请求");
        CepRuleDryRunService.CepDryRunResult result = cepRuleDryRunService.dryRun(request.getCompiledRuleJson());
        return ApiResponse.success(result);
    }

    @Data
    public static class SandboxReplayRequest {
        private String symbol;
        private String targetTime;
        private String excludeWhaleTxHash;
    }

    /**
     * What-If 反事实模拟沙箱接口：模拟排除指定鲸鱼大单时价格与 RSI 量化指标的双轨收敛偏差
     */
    @PostMapping("/sandbox/replay")
    @com.crypto.cognition.logging.RecordDecision(actionType = "REPLAY_RUN")
    public ApiResponse<CounterfactualReplayService.ReplayResult> replayCounterfactual(@RequestBody SandboxReplayRequest request) {
        String symbol = request.getSymbol() != null ? request.getSymbol() : "BTCUSDT";
        log.info("What-If 反事实模拟沙箱请求: symbol={}, targetTime={}, excludeHash={}",
                symbol, request.getTargetTime(), request.getExcludeWhaleTxHash());
        CounterfactualReplayService.ReplayResult result = counterfactualReplayService.replay(symbol, request.getTargetTime(), request.getExcludeWhaleTxHash());
        return ApiResponse.success(result);
    }

    @Data
    public static class ShareReplayRequest {
        private long userId;
        private String title;
        private String description;
        private String symbol;
        private String eventTime; // "yyyy-MM-dd HH:mm:ss"
        private String mutationSpec;
        private String postOutcomeAnalysis;
    }

    /**
     * 匿名分享反事实 What-If 回放至公共画廊
     */
    @PostMapping("/sandbox/share")
    public ApiResponse<String> shareReplay(@RequestBody ShareReplayRequest request) {
        log.info("分享反事实回放请求: userId={}, title={}, symbol={}",
                request.getUserId(), request.getTitle(), request.getSymbol());
        java.time.format.DateTimeFormatter formatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        LocalDateTime eventTime = LocalDateTime.parse(request.getEventTime().replace("T", " ").substring(0, 19), formatter);

        String sharedId = replayShareService.shareReplay(
                request.getUserId(),
                request.getTitle(),
                request.getDescription(),
                request.getSymbol(),
                eventTime,
                request.getMutationSpec(),
                request.getPostOutcomeAnalysis()
        );
        return ApiResponse.success(sharedId);
    }

    /**
     * 获取公共匿名共享画廊列表
     */
    @GetMapping("/sandbox/gallery")
    public ApiResponse<List<ReplayShareService.SharedReplayDto>> getGallery(
            @RequestParam(value = "symbol", required = false) String symbol,
            @RequestParam(value = "sortBy", required = false, defaultValue = "CREATED") String sortBy,
            @RequestParam(value = "limit", required = false, defaultValue = "20") int limit) {
        log.info("获取公共匿名共享画廊请求: symbol={}, sortBy={}, limit={}", symbol, sortBy, limit);
        List<ReplayShareService.SharedReplayDto> gallery = replayShareService.listSharedReplays(symbol, sortBy, limit);
        return ApiResponse.success(gallery);
    }

    /**
     * 为公共画廊中的某条匿名共享回放点赞热度加一
     */
    @PostMapping("/sandbox/gallery/{id}/like")
    public ApiResponse<Boolean> likeSharedReplay(@PathVariable("id") String id) {
        log.info("点赞公共画廊回放记录: id={}", id);
        boolean success = replayShareService.likeReplay(id);
        return ApiResponse.success(success);
    }

    /**
     * 数据质量异常因果诊断接口 (3.1)。
     */
    @PostMapping("/diagnose")
    public ApiResponse<DqDiagnoseResponse> diagnoseDqAnomalies(@RequestBody DqDiagnoseRequest request) {
        log.info("接收到数据质量因果自愈诊断请求: symbol={}, source={}, total={}",
                request.getSymbol(), request.getSource(), request.getTotalCount());
        return ApiResponse.success(dqDiagnosisService.diagnose(request));
    }

    // ══════════════════════════════════════════════════════════
    // 运维诊断、用户看板与 Flink 扩缩容建议接口。
    // ══════════════════════════════════════════════════════════

    @Data
    public static class OpsDiagnoseRequest {
        private String serviceName;
        private String errorMessage;
        private String stackTrace;
    }

    /**
     * 手动触发 Ops Copilot 故障归因分析接口 (3.4)
     */
    @PostMapping("/ops/diagnose")
    public ApiResponse<OpsCopilotService.DiagnosisResult> diagnoseOps(@RequestBody OpsDiagnoseRequest request) {
        log.info("接收到 Ops Copilot 手动故障诊断请求: service={}", request.getServiceName());
        if (opsCopilotService == null) {
            throw new IllegalStateException("OpsCopilotService is not initialized");
        }
        OpsCopilotService.DiagnosisResult result = opsCopilotService.diagnose(
                request.getServiceName(), request.getErrorMessage(), request.getStackTrace()
        );
        // 是否实际降级由服务内部决定，控制器不能仅凭路由能力静态标注来源。
        // Sidecar 调用结果由低基数传输指标记录，避免把正常 Python 响应误报为 Java 降级。
        return ApiResponse.success(result);
    }

    @Data
    public static class ScalingSuggestionsRequest {
        private FlinkScalingAdvisor.ScalingMetrics metrics;
        private List<FlinkScalingAdvisor.MacroCalendarEvent> events;
        private int currentParallelism;
        private int slotsPerTaskManager;
    }

    /**
     * Flink 预测性智能化弹性扩缩容容量建议接口 (3.8)
     */
    @PostMapping("/scaling/suggestions")
    public ApiResponse<FlinkScalingAdvisor.ScalingSuggestion> getScalingSuggestions(@RequestBody ScalingSuggestionsRequest request) {
        log.info("接收到 Flink 弹性扩缩容建议评估请求");
        if (flinkScalingAdvisor == null) {
            throw new IllegalStateException("FlinkScalingAdvisor is not initialized");
        }
        FlinkScalingAdvisor.ScalingSuggestion suggestion = flinkScalingAdvisor.suggestScaling(
                request.getMetrics(),
                request.getEvents(),
                request.getCurrentParallelism(),
                request.getSlotsPerTaskManager()
        );
        return ApiResponse.success(suggestion);
    }

    @Data
    public static class DashboardSaveRequest {
        private String id;
        private Long userId;
        private String title;
        private String viewSpec;
    }

    /**
     * 保存/更新用户自定义 Living 看板接口 (3.6)
     */
    @PostMapping("/dashboard/save")
    public ApiResponse<UserDashboardEntity> saveDashboard(@RequestBody DashboardSaveRequest request) {
        log.info("接收到保存看板请求: title={}, userId={}", request.getTitle(), request.getUserId());
        if (userDashboardService == null) {
            throw new IllegalStateException("UserDashboardService is not initialized");
        }
        UserDashboardEntity saved = userDashboardService.save(
                request.getId(), request.getUserId(), request.getTitle(), request.getViewSpec()
        );
        return ApiResponse.success(saved);
    }

    /**
     * 读取指定自定义看板接口 (3.6)
     */
    @GetMapping("/dashboard/load/{id}")
    public ApiResponse<UserDashboardEntity> loadDashboard(@PathVariable("id") String id) {
        log.info("接收到加载看板请求: id={}", id);
        if (userDashboardService == null) {
            throw new IllegalStateException("UserDashboardService is not initialized");
        }
        Optional<UserDashboardEntity> dashboard = userDashboardService.load(id);
        return dashboard.map(ApiResponse::success)
                .orElseGet(() -> ApiResponse.success(null));
    }

    @Data
    public static class DashboardShareRequest {
        private String id;
        private Long userId;
    }

    /**
     * 授权生成高抗碰撞 SHA-256 看板共享提取码接口 (3.6)
     */
    @PostMapping("/dashboard/share")
    public ApiResponse<String> shareDashboard(@RequestBody DashboardShareRequest request) {
        log.info("接收到分享看板授权请求: id={}, userId={}", request.getId(), request.getUserId());
        if (userDashboardService == null) {
            throw new IllegalStateException("UserDashboardService is not initialized");
        }
        String shareCode = userDashboardService.share(request.getId(), request.getUserId());
        return ApiResponse.success(shareCode);
    }

    /**
     * 根据共享提取码拉取公开分享的看板接口 (3.6)
     */
    @GetMapping("/dashboard/share/{shareCode}")
    public ApiResponse<UserDashboardEntity> loadDashboardByShareCode(@PathVariable("shareCode") String shareCode) {
        log.info("接收到通过共享提取码加载看板请求: shareCode={}", shareCode);
        if (userDashboardService == null) {
            throw new IllegalStateException("UserDashboardService is not initialized");
        }
        Optional<UserDashboardEntity> dashboard = userDashboardService.loadByShareCode(shareCode);
        return dashboard.map(ApiResponse::success)
                .orElseGet(() -> ApiResponse.success(null));
    }

    /**
     * 加载看板共享广场公开列表接口 (3.6)
     */
    @GetMapping("/dashboard/gallery")
    public ApiResponse<List<UserDashboardEntity>> getPublicGallery() {
        log.info("接收到加载公共看板广场列表请求");
        if (userDashboardService == null) {
            throw new IllegalStateException("UserDashboardService is not initialized");
        }
        List<UserDashboardEntity> gallery = userDashboardService.getPublicGallery();
        return ApiResponse.success(gallery);
    }

    /**
     * 手动触发或查询月度个人复盘诊断报告接口
     *
     * @param userId 用户 ID
     * @param year   年份
     * @param month  月份
     * @return 报告 Markdown 串
     */
    @PostMapping("/report/monthly")
    public ApiResponse<String> generateMonthlyReport(
            @RequestParam("userId") Long userId,
            @RequestParam("year") int year,
            @RequestParam("month") int month) {
        log.info("接收到手动触发生成月度报告请求: userId={}, period={}-{}", userId, year, month);
        String report = monthlyReviewService.generateMonthlyReport(userId, year, month);
        return ApiResponse.success(report);
    }

    private static String exceptionType(Throwable failure) {
        return failure == null ? "UnknownFailure" : failure.getClass().getSimpleName();
    }
}
