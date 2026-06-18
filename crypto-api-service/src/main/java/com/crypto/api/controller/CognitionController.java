package com.crypto.api.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.api.cognition.sidecar.CognitionRouteOwnership;
import com.crypto.api.cognition.sidecar.CognitionPyClient;
import com.crypto.api.security.CurrentUserContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.crypto.cognition.cep.CepRuleCompiler;
import com.crypto.cognition.cep.FlinkDryRunService;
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
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.crypto.cognition.llm.LlmGateway;
import com.crypto.cognition.llm.LlmRequest;
import com.crypto.cognition.llm.LlmPurpose;
import com.crypto.cognition.llm.LlmResponse;
import com.crypto.cognition.llm.FallbackStrategy;

import com.crypto.cognition.ops.OpsCopilotService;
import com.crypto.cognition.model.ModelDriftService;
import com.crypto.api.service.UserDashboardService;
import com.crypto.api.entity.UserDashboardEntity;
import com.crypto.cognition.feedback.ModelRetrainService;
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
@SuppressWarnings("deprecation") // P3 route ownership intentionally keeps legacy Java fallback services visible.
public class CognitionController {

    private final WhyEngineService whyEngineService;
    private final AlertService alertService;
    private final AlertRecordMapper alertRecordMapper;
    private final ObjectMapper objectMapper;
    private final FeedbackLogger feedbackLogger;
    private final JdbcTemplate clickHouseJdbcTemplate;

    // Phase 2 新增注入服务
    // [3.1.0] Java agent 与会话存储已退役，对话相关请求统一转发 Python 认知 Sidecar
    private final CognitionPyClient cognitionPyClient;
    private final CepRuleCompiler cepRuleCompiler;
    private final FlinkDryRunService flinkDryRunService;
    private final CounterfactualReplayService counterfactualReplayService;
    private final ReplayShareService replayShareService;
    private final LlmGateway llmGateway;

    // Phase 3 新增注入服务
    private final OpsCopilotService opsCopilotService;
    private final ModelDriftService modelDriftService;
    private final UserDashboardService userDashboardService;
    private final ModelRetrainService modelRetrainService;
    private final FlinkScalingAdvisor flinkScalingAdvisor;
    private final MonthlyReviewService monthlyReviewService;

    @Autowired
    public CognitionController(
            WhyEngineService whyEngineService,
            AlertService alertService,
            AlertRecordMapper alertRecordMapper,
            ObjectMapper objectMapper,
            FeedbackLogger feedbackLogger,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            CognitionPyClient cognitionPyClient,
            CepRuleCompiler cepRuleCompiler,
            FlinkDryRunService flinkDryRunService,
            CounterfactualReplayService counterfactualReplayService,
            ReplayShareService replayShareService,
            LlmGateway llmGateway,
            @Autowired(required = false) OpsCopilotService opsCopilotService,
            @Autowired(required = false) ModelDriftService modelDriftService,
            @Autowired(required = false) UserDashboardService userDashboardService,
            @Autowired(required = false) ModelRetrainService modelRetrainService,
            @Autowired(required = false) FlinkScalingAdvisor flinkScalingAdvisor,
            MonthlyReviewService monthlyReviewService) {
        this.whyEngineService = whyEngineService;
        this.alertService = alertService;
        this.alertRecordMapper = alertRecordMapper;
        this.objectMapper = objectMapper;
        this.feedbackLogger = feedbackLogger;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.cognitionPyClient = cognitionPyClient;
        this.cepRuleCompiler = cepRuleCompiler;
        this.flinkDryRunService = flinkDryRunService;
        this.counterfactualReplayService = counterfactualReplayService;
        this.replayShareService = replayShareService;
        this.llmGateway = llmGateway;
        this.opsCopilotService = opsCopilotService;
        this.modelDriftService = modelDriftService;
        this.userDashboardService = userDashboardService;
        this.modelRetrainService = modelRetrainService;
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
            log.warn("序列化预警元数据失败", e);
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
                log.error("异步更新预警归因解释失败: {}", e.getMessage());
            }
        }

        return javaFallbackSuccess("/api/cognition/why/{alertId}", whyResponse);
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
    public ApiResponse<CognitionKpiResponse> getKpiReport() {
        log.info("接收到获取追因决策 KPI 指标报告请求");

        String sql = "SELECT " +
                "  median(decision_latency_ms) as mttd_ms, " +
                "  count() as total_decisions, " +
                "  countIf(decision_action = 'ACCEPT') as accept_count, " +
                "  countIf(decision_action = 'REJECT') as reject_count, " +
                "  countIf(decision_action = 'HOLD') as hold_count " +
                "FROM cog_feedback_log";

        try {
            CognitionKpiResponse kpi = clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    return CognitionKpiResponse.builder()
                            .mttdMs(rs.getLong("mttd_ms"))
                            .totalDecisions(rs.getLong("total_decisions"))
                            .acceptCount(rs.getLong("accept_count"))
                            .rejectCount(rs.getLong("reject_count"))
                            .holdCount(rs.getLong("hold_count"))
                            .build();
                }
                return CognitionKpiResponse.builder()
                        .mttdMs(0)
                        .totalDecisions(0)
                        .acceptCount(0)
                        .rejectCount(0)
                        .holdCount(0)
                        .build();
            });
            return ApiResponse.success(kpi);
        } catch (Exception e) {
            log.error("从 ClickHouse 查询追因决策 KPI 指标失败", e);
            return ApiResponse.success(CognitionKpiResponse.builder()
                    .mttdMs(0)
                    .totalDecisions(0)
                    .acceptCount(0)
                    .rejectCount(0)
                    .holdCount(0)
                    .build());
        }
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
            // 异步写入，避免阻塞前端；ClickHouse 写入失败时降级为 INFO 日志，不向前端报错
            String sql = "INSERT INTO cog_kpi_event " +
                    "(event_time, event_type, alert_id, symbol, latency_ms, client_ts, extra_json) " +
                    "VALUES (now64(3), ?, ?, ?, ?, ?, ?)";
            clickHouseJdbcTemplate.update(sql,
                    request.getEventType(),
                    request.getAlertId(),
                    request.getSymbol(),
                    request.getLatencyMs(),
                    request.getClientTs(),
                    request.getExtra());
        } catch (Exception e) {
            // 表可能尚未创建（ChangeLog 滞后），不阻断埋点链路
            log.info("[KPI Event][fallback-log] type={} alertId={} symbol={} latencyMs={} clientTs={}",
                    request.getEventType(), request.getAlertId(), request.getSymbol(),
                    request.getLatencyMs(), request.getClientTs());
            if (log.isDebugEnabled()) {
                log.debug("KPI event write failed: {}", e.getMessage());
            }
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
    // Phase 2 新增：多轮会话聊天与会话管理 REST API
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
            log.error("Python 认知 Sidecar [{}] 调用失败: status={}, error={}",
                    action, e.getStatusCode(), e.getMessage());
            return ApiResponse.error(503, "认知服务暂不可用，请稍后重试");
        }
    }

    @FunctionalInterface
    private interface PyCall {
        JsonNode execute() throws CognitionPyClient.CognitionPyException;
    }

    // ══════════════════════════════════════════════════════════
    // Phase 2 新增：Flink CEP 规则热注入与沙箱模拟 REST API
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
        return javaFallbackSuccess("/api/cognition/cep/compile", compiledJson);
    }

    @Data
    public static class CepDryRunRequest {
        private String compiledRuleJson;
    }

    /**
     * 30天历史数据 Dry-Run 诊断接口：在 Mini-Cluster 级内存数据上回放规则并返回评估诊断
     */
    @PostMapping("/cep/dryrun")
    public ApiResponse<FlinkDryRunService.FlinkDryRunResult> dryRunCepRule(@RequestBody CepDryRunRequest request) {
        log.info("规则 Dry-run 诊断回放请求");
        FlinkDryRunService.FlinkDryRunResult result = flinkDryRunService.dryRun(request.getCompiledRuleJson());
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

    @Data
    public static class DqDiagnoseRequest {
        private String symbol;
        private String source;
        private long eventTime;
        private int totalCount;
        private int clockSkewCount;
        private int latencySpikeCount;
        private int seqGapCount;
        private double avgDqScore;
        private List<String> reasonCodes;
        private List<String> reasonDetails;
    }

    @Data
    public static class DqDiagnoseResponse {
        private String cause;
        private float confidence;
        private String suggestedAction;
        private String reason;
    }

    /**
     * 数据质量异常因果诊断接口 (3.1)
     * <p>对聚合窗口内的数据质量指标进行智能因果归因与自愈处方生成，优先采用大模型诊断，失败时退避为规则引擎</p>
     */
    @PostMapping("/diagnose")
    public ApiResponse<DqDiagnoseResponse> diagnoseDqAnomalies(@RequestBody DqDiagnoseRequest request) {
        log.info("接收到数据质量因果自愈诊断请求: symbol={}, source={}, total={}",
                request.getSymbol(), request.getSource(), request.getTotalCount());

        String systemPrompt = "You are an expert crypto data quality diagnostic engine. Analyze the given 5-second aggregated data quality metrics for a symbol and source, and diagnose the most likely root cause.\n" +
                "Return ONLY a valid JSON object matching this schema:\n" +
                "{\n" +
                "  \"cause\": \"clock_skew\" | \"latency_spike\" | \"seq_gap\" | \"unknown\",\n" +
                "  \"confidence\": float (between 0.0 and 1.0),\n" +
                "  \"suggestedAction\": \"quarantine\" | \"throttle\" | \"warn\" | \"ignore\",\n" +
                "  \"reason\": \"Brief explanation of the diagnosis\"\n" +
                "}";

        String userMessage = String.format(
                "Metrics for symbol: %s, source: %s\n" +
                "Event time: %d\n" +
                "Total items: %d\n" +
                "Clock skew anomalies: %d\n" +
                "Latency spike anomalies: %d\n" +
                "Sequence gap anomalies: %d\n" +
                "Average DQ Score: %.4f\n" +
                "Distinct reason codes: %s\n" +
                "Reason details: %s",
                request.getSymbol(), request.getSource(), request.getEventTime(),
                request.getTotalCount(), request.getClockSkewCount(), request.getLatencySpikeCount(),
                request.getSeqGapCount(), request.getAvgDqScore(),
                request.getReasonCodes() != null ? request.getReasonCodes().toString() : "[]",
                request.getReasonDetails() != null ? request.getReasonDetails().toString() : "[]"
        );

        LlmRequest llmRequest = LlmRequest.builder()
                .purpose(LlmPurpose.DQ_DIAGNOSTIC)
                .systemPrompt(systemPrompt)
                .userMessage(userMessage)
                .budgetTokens(2000)
                .temperature(0.1) // 降低温度以确保高确定性的 JSON 输出
                .fallbackStrategy(FallbackStrategy.SMALLER_MODEL)
                .build();

        DqDiagnoseResponse response = null;
        try {
            LlmResponse llmResponse = llmGateway.complete(llmRequest);
            String content = llmResponse.getContent().trim();
            
            // 去除 markdown 标记
            if (content.startsWith("```json")) {
                content = content.substring(7);
            } else if (content.startsWith("```")) {
                content = content.substring(3);
            }
            if (content.endsWith("```")) {
                content = content.substring(0, content.length() - 3);
            }
            content = content.trim();

            response = objectMapper.readValue(content, DqDiagnoseResponse.class);
            log.info("LLM 诊断成功: cause={}, confidence={}", response.getCause(), response.getConfidence());
        } catch (Exception e) {
            log.warn("LLM 诊断失败或格式损坏，将使用规则引擎降级诊断，异常: {}", e.getMessage());
        }

        // 规则自愈退避防线
        if (response == null || response.getCause() == null) {
            response = new DqDiagnoseResponse();
            if (request.getClockSkewCount() > 0 && request.getClockSkewCount() >= request.getLatencySpikeCount() && request.getClockSkewCount() >= request.getSeqGapCount()) {
                response.setCause("clock_skew");
                response.setConfidence(0.90f);
                response.setSuggestedAction("throttle");
                response.setReason("规则自愈退避防线：检测到大量时钟偏置异常 (clock_skew)。");
            } else if (request.getLatencySpikeCount() > 0 && request.getLatencySpikeCount() >= request.getClockSkewCount() && request.getLatencySpikeCount() >= request.getSeqGapCount()) {
                response.setCause("latency_spike");
                response.setConfidence(0.85f);
                response.setSuggestedAction("warn");
                response.setReason("规则自愈退避防线：检测到网路延迟大 (latency_spike)。");
            } else if (request.getSeqGapCount() > 0 && request.getSeqGapCount() >= request.getClockSkewCount() && request.getSeqGapCount() >= request.getLatencySpikeCount()) {
                response.setCause("seq_gap");
                response.setConfidence(0.80f);
                response.setSuggestedAction("quarantine");
                response.setReason("规则自愈退避防线：检测到序列递增不连续异常 (seq_gap)。");
            } else {
                response.setCause("unknown");
                response.setConfidence(0.50f);
                response.setSuggestedAction("ignore");
                response.setReason("规则自愈退避防线：未识别出明显的数据异常特征模式。");
            }
        }

        return ApiResponse.success(response);
    }

    // ══════════════════════════════════════════════════════════
    // Phase 3 & 4 新增：Ops 诊断、模型漂移影子流、主动学习与 Flink 预测性扩缩容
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
        return javaFallbackSuccess("/api/cognition/ops/diagnose", result);
    }

    @Data
    public static class ModelDriftCheckRequest {
        private double currentMae;
        private String activeModelVersion;
        private String candidateModelVersion;
        private String candidateModelPath;
    }

    /**
     * 手动触发模型漂移评估与影子流热切换接口 (3.5)
     */
    @PostMapping("/model/drift-check")
    public ApiResponse<Boolean> checkModelDrift(@RequestBody ModelDriftCheckRequest request) {
        log.info("接收到模型漂移监测与影子切换请求: active={}, candidate={}",
                request.getActiveModelVersion(), request.getCandidateModelVersion());
        if (modelDriftService == null) {
            throw new IllegalStateException("ModelDriftService is not initialized");
        }
        boolean triggered = modelDriftService.checkDriftAndSwitch(
                request.getCurrentMae(),
                request.getActiveModelVersion(),
                request.getCandidateModelVersion(),
                request.getCandidateModelPath()
        );
        return ApiResponse.success(triggered);
    }

    @Data
    public static class ModelRetrainRequest {
        private String modelName;
    }

    /**
     * 手动/定时触发主动学习反馈重训管道评估接口 (3.7)
     */
    @PostMapping("/model/retrain")
    public ApiResponse<String> retrainModel(@RequestBody ModelRetrainRequest request) {
        log.info("接收到主动学习再训练评估请求: modelName={}", request.getModelName());
        if (modelRetrainService == null) {
            throw new IllegalStateException("ModelRetrainService is not initialized");
        }
        Optional<String> newVersion = modelRetrainService.evaluateAndTriggerRetrain(request.getModelName());
        return ApiResponse.success(newVersion.orElse(""));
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
        return javaFallbackSuccess("/api/cognition/report/monthly", report);
    }

    private static <T> ApiResponse<T> javaFallbackSuccess(String javaPath, T data) {
        CognitionRouteOwnership.Policy policy = CognitionRouteOwnership.require(javaPath);
        return ApiResponse.success(data)
                .withFallbackMetadata("java-fallback", policy.fallbackReason());
    }
}
