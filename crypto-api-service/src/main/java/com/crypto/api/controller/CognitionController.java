package com.crypto.api.controller;

import com.crypto.api.cognition.outbound.CognitionPyClient;
import com.crypto.api.cognition.outbound.CognitionStreamResponse;
import com.crypto.api.cognition.routing.CognitionPrincipalScope;
import com.crypto.api.cognition.routing.CognitionRouteOwnership;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.CognitionKpiQueryRequest;
import com.crypto.api.dto.cognition.DqDiagnoseRequest;
import com.crypto.api.dto.cognition.DqDiagnoseResponse;
import com.crypto.api.dto.cognition.WhyAnalysisView;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.cognition.AlertCaseEvent;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.CognitionKpiQueryService;
import com.crypto.api.service.CognitionStreamAdmissionGuard;
import com.crypto.api.service.DqDiagnosisService;
import com.crypto.api.service.KpiEventService;
import com.crypto.cognition.cep.CepRuleCompiler;
import com.crypto.cognition.cep.CepRuleDryRunService;
import com.crypto.cognition.evidence.model.DataProvenance;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.logging.CognitionKpiResponse;
import com.crypto.cognition.logging.DecisionPrincipal;
import com.crypto.cognition.logging.FeedbackEvent;
import com.crypto.cognition.logging.FeedbackLogger;
import com.crypto.cognition.logging.FeedbackRequest;
import com.crypto.cognition.logging.RecordDecision;
import com.crypto.cognition.ops.FlinkScalingAdvisor;
import com.crypto.cognition.ops.OpsCopilotService;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.report.MonthlyReviewService;
import com.crypto.cognition.sandbox.CounterfactualReplayService;
import com.crypto.cognition.sandbox.ReplayShareService;
import com.crypto.cognition.why.WhyEngineService;
import com.crypto.cognition.why.model.WhyResponse;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.utils.DateTimeUtil;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

/**
 * 认知层因果推断与主动协作控制器
 * <p>
 * 提供认知追因服务 REST API 接口，并全面升级支持多轮主动协作会话、NL 规则编译、
 * 历史 Dry-run 诊断沙箱以及反事实 (What-If) 指标轨迹对比回放。
 * </p>
 *
 */
@Slf4j
@RestController
@RequestMapping("/api/cognition")
public class CognitionController {

    /** 认知响应信封的 source：由 Sidecar 生成，或确定性降级。 */
    static final String SOURCE_SIDECAR = "SIDECAR";
    static final String SOURCE_FALLBACK = "DETERMINISTIC_FALLBACK";

    private static final int CHAT_MESSAGE_MAX_LENGTH = 8_000;
    private static final long CHAT_WAIT_RESERVE_MS = 15_000;
    private static final String COGNITION_ERROR_HEADER = "X-Cognition-Error";
    private static final int KPI_EVENT_EXTRA_MAX_LENGTH = 16_384;

    private static final java.util.regex.Pattern SESSION_ID_PATTERN =
            java.util.regex.Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:-]{7,63}$");

    private final WhyEngineService whyEngineService;
    private final AlertService alertService;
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

    // Java 持有运行态证据和确定性扩缩容策略。
    private final OpsCopilotService opsCopilotService;
    private final FlinkScalingAdvisor flinkScalingAdvisor;
    private final MonthlyReviewService monthlyReviewService;
    private final CognitionStreamAdmissionGuard streamAdmissionGuard;

    @Autowired
    public CognitionController(
            WhyEngineService whyEngineService,
            AlertService alertService,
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
            @Autowired(required = false) FlinkScalingAdvisor flinkScalingAdvisor,
            MonthlyReviewService monthlyReviewService,
            CognitionStreamAdmissionGuard streamAdmissionGuard) {
        this.whyEngineService = whyEngineService;
        this.alertService = alertService;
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
        this.flinkScalingAdvisor = flinkScalingAdvisor;
        this.monthlyReviewService = monthlyReviewService;
        this.streamAdmissionGuard = streamAdmissionGuard;
    }

    /**
     * 对指定预警记录执行 Why-Engine 深度追因分析并返回结构化因果叙事结果。
     */
    @GetMapping("/why/{alertId}")
    public ApiResponse<WhyAnalysisView> getWhyAnalysis(@PathVariable("alertId") String alertId) {
        log.info("接收到 Why-Engine 追因分析请求，alertId={}", alertId);

        AlertRecord alert = requireAccessibleAlert(alertId);
        if (alert.getTriggerTime() == null) {
            // 追因查询必须围绕真实发生时间取证；不能用当前时间伪造历史窗口。
            log.warn("预警缺少触发时间，拒绝构建追因证据图，alertId={}", alertId);
            throw BusinessException.badRequest("预警缺少有效触发时间");
        }

        var principal = CurrentUserContext.get();
        if (principal == null || principal.getTenantId() == null || principal.getUserId() == null) {
            throw BusinessException.unauthenticated("缺少有效的租户身份");
        }
        MarketEvent trigger = AlertCaseEvent.from(alert, objectMapper,
                new CaseReader(principal.getTenantId(), principal.getUserId(), principal.hasRole("ADMIN")));

        WhyResponse whyResponse = whyEngineService.analyze(trigger);

        if (whyResponse != null && whyResponse.getSummary() != null) {
            try {
                alertService.updateAlertExplanation(alert.getId(), whyResponse.getSummary());
            } catch (Exception e) {
                log.error("异步更新预警归因解释失败: reason={}", exceptionType(e));
            }
        }

        ApiResponse<WhyAnalysisView> response = ApiResponse.success(
                whyResponse == null ? null : WhyAnalysisView.from(whyResponse));
        if (whyResponse != null && whyResponse.getExecutionPath() != null) {
            boolean fallback = SOURCE_FALLBACK.equals(whyResponse.getExecutionPath());
            response.withFallbackMetadata(whyResponse.getExecutionPath(),
                    fallback ? whyResponse.getDegradedReason() : null);
        }
        return response;
    }

    /**
     * 上报风控决策反馈埋点日志。
     */
    @PostMapping("/feedback")
    public ApiResponse<Void> submitFeedback(@Valid @RequestBody FeedbackRequest request) {
        LocalDateTime receivedAt = DateTimeUtil.nowUtc();
        FeedbackEvent.DecisionAction action = feedbackAction(request.getDecisionAction());
        AlertRecord alert = requireAccessibleAlert(request.getAlertId());
        if (alert.getAlertId() == null || alert.getAlertId().isBlank()
                || alert.getSymbol() == null || alert.getSymbol().isBlank() || alert.getTriggerTime() == null) {
            throw BusinessException.badRequest("预警缺少有效的反馈事实");
        }
        LocalDateTime readTime = request.getReadTime();
        // 浏览器仅上报整秒，比较时保留同一秒内的合法查阅。
        if (readTime == null || readTime.isBefore(alert.getTriggerTime().truncatedTo(ChronoUnit.SECONDS))
                || readTime.isAfter(receivedAt) || alert.getTriggerTime().isAfter(receivedAt)) {
            throw BusinessException.badRequest("反馈查阅时间须位于预警触发与服务端接收之间");
        }
        FeedbackEvent event = new FeedbackEvent(
                alert.getAlertId(), alert.getSymbol(), alert.getTriggerTime(), readTime, receivedAt, action,
                request.getUserFeedback() == null ? "" : request.getUserFeedback(), CurrentUserContext.requireTenantId());
        try {
            feedbackLogger.logFeedbackAsync(event);
        } catch (RejectedExecutionException e) {
            throw new BusinessException(BizCode.SERVICE_UNAVAILABLE, "认知反馈暂不可提交，请稍后重试", e);
        }
        return ApiResponse.success(null);
    }

    private AlertRecord requireAccessibleAlert(String alertId) {
        if (alertId == null || alertId.isBlank()) {
            throw BusinessException.badRequest("预警标识不能为空");
        }
        String identifier = alertId.trim();
        Long id = null;
        try {
            id = Long.parseLong(identifier);
        } catch (NumberFormatException ignored) {
            // 业务标识使用独立查询。
        }
        AlertRecord alert = id == null ? alertService.getAlertByExternalId(identifier) : alertService.getAlertById(id);
        if (alert == null) {
            throw BusinessException.notFound("预警记录");
        }
        return alert;
    }

    private static FeedbackEvent.DecisionAction feedbackAction(String value) {
        if (value != null) {
            try {
                return FeedbackEvent.DecisionAction.valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // 业务校验使用稳定的公开提示。
            }
        }
        throw BusinessException.badRequest("不支持的反馈动作");
    }

    /**
     * 获取追因决策的 KPI 指标报告（包括中位决策耗时 MTTD）。
     */
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200", description = "OK", useReturnTypeSchema = true),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "400", description = "模拟盘账户标识格式无效",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(ref = "#/components/schemas/ApiResponseVoid"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "404", description = "模拟盘账户不存在或不可访问",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(ref = "#/components/schemas/ApiResponseVoid"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "500", description = "KPI 查询执行失败",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(ref = "#/components/schemas/ApiResponseVoid"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503", description = "KPI 数据服务暂不可用",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(ref = "#/components/schemas/ApiResponseVoid"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "504", description = "KPI 查询超时",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(ref = "#/components/schemas/ApiResponseVoid")))
    })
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
     * 接收前端 KPI 事件埋点（alert_view / alert_action / evidence_drilldown 等）。
     * <p>
     * 设计目标：以最低代价收集"用户从看到告警 → 完成决策"全生命周期的耗时分布，
     * 为退出门指标"告警→决策耗时下降 ≥ 30%"提供基线数据。
     * </p>
     * <p>
     * 表 {@code cog_kpi_event}（DDL 详见 docker/clickhouse/init/schema-00-layered.sql）
     * 已存在则直接写入；不存在时降级为仅日志记录（不阻断主流程）。
     * </p>
     */
    @PostMapping("/kpi/event")
    public ApiResponse<Void> trackKpiEvent(@Valid @RequestBody KpiEventRequest request) {
        if (request == null || request.getEventType() == null || request.getEventType().isBlank()) {
            return ApiResponse.success(null);
        }
        Long tenantId = CurrentUserContext.requireTenantId();
        try {
            kpiEventService.recordClientEvent(
                    request.getEventType(),
                    request.getAlertId(),
                    request.getSymbol(),
                    request.getLatencyMs(),
                    request.getClientTs(),
                    request.getExtra(),
                    tenantId
            );
        } catch (Exception e) {
            log.info("KPI 事件埋点写入失败，已降级为不阻断主流程: type={} alertId={} symbol={} reason={}",
                    request.getEventType(), request.getAlertId(), request.getSymbol(), e.getClass().getSimpleName());
        }
        return ApiResponse.success(null);
    }

    /** KPI 事件埋点 DTO，与前端 trackKpiEvent payload 对齐。 */
    @Data
    public static class KpiEventRequest {
        @NotBlank
        @Size(max = 64)
        private String eventType;
        @Size(max = 128)
        private String alertId;
        @Size(max = 64)
        private String symbol;
        @PositiveOrZero
        @Max(86_400_000)
        private Long latencyMs;
        private Long clientTs;
        @Size(max = KPI_EVENT_EXTRA_MAX_LENGTH)
        private String extra;
    }

    // ══════════════════════════════════════════════════════════
    // 多轮对话与会话管理由 Java 公共门面转发到 Python Sidecar。
    // ══════════════════════════════════════════════════════════

    @Data
    public static class ChatRequest {
        @NotBlank
        @Size(min = 8, max = 64)
        @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9._:-]*$")
        private String sessionId;
        @Size(max = 64)
        private String symbol;
        @NotBlank
        @Size(max = CHAT_MESSAGE_MAX_LENGTH)
        private String message;
        @NotBlank
        @Size(min = 8, max = 64)
        @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9._:-]*$")
        private String requestId;
        @Positive
        private Long maxWaitMs;
        @Pattern(regexp = "^(agent|facts_only)$")
        private String mode = "agent";
        /** 从哪类页面发起（与侧车 ChatContext.kind 同一组取值）。 */
        @Pattern(regexp = "^(GENERAL|ALERT|MARKET|ARBITRAGE|DATA_QUALITY|OPERATIONS|ANALYSIS)$")
        private String kind;
        /** 针对的预警业务 id。 */
        @Size(max = 64)
        @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9._:-]*$")
        private String alertId;
        /** 针对的证据节点，至多 20 个。 */
        @Size(max = 20)
        private List<@Size(max = 128) @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9._:-]*$") String> evidenceNodeIds;
    }

    /** 把请求中的结构化上下文按侧车 ChatContext 的字段转出；一项都没有时不带。 */
    private static void putContext(Map<String, Object> payload, ChatRequest request) {
        Map<String, Object> context = new LinkedHashMap<>();
        if (request.getKind() != null) {
            context.put("kind", request.getKind());
        }
        if (request.getAlertId() != null) {
            context.put("alertId", request.getAlertId());
        }
        if (request.getEvidenceNodeIds() != null && !request.getEvidenceNodeIds().isEmpty()) {
            context.put("evidenceNodeIds", List.copyOf(request.getEvidenceNodeIds()));
        }
        if (!context.isEmpty()) {
            payload.put("context", context);
        }
    }

    /**
     * 发起多轮智能对话（执行受限调查循环，返回工具步骤及答案）
     */
    @PostMapping("/chat")
    public ResponseEntity<ApiResponse<JsonNode>> runChatSession(@Valid @RequestBody ChatRequest request) {
        if (request.getMessage() == null || request.getMessage().isBlank()) {
            return ResponseEntity.badRequest().body(ApiResponse.error(400, "对话内容 message 不能为空"));
        }
        if (request.getRequestId() == null || request.getRequestId().isBlank()) {
            return ResponseEntity.badRequest().body(ApiResponse.error(400, "对话 requestId 不能为空"));
        }
        Long userId = requireAuthenticatedUserId();
        CognitionPyClient.PrincipalContext principal = principalContext(
                userId, request.getRequestId(), CognitionPrincipalScope.CHAT);
        ResponseEntity<ApiResponse<JsonNode>> response = forwardToPyPreservingConflict(
                () -> withChatWaitBudget(request.getMaxWaitMs(), () -> postToPy(
                        pythonPath("/api/cognition/chat"), chatPayload(request, userId), principal)),
                "对话", true);
        ApiResponse<JsonNode> body = response.getBody();
        JsonNode data = body == null ? null : body.getData();
        if (response.getStatusCode().is2xxSuccessful() && data != null) {
            recordServerAgentResponse(request, data, principal.tenantId());
            markChatSource(body);
        }
        return response;
    }

    @Operation(
            summary = "流式智能对话",
            description = "SSE 协议版本 1；按 sequence 消费 session/step/delta/final/error/done，done 为唯一终态。")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Agent SSE event stream",
                    content = @Content(
                            mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                            schema = @io.swagger.v3.oas.annotations.media.Schema(
                                    implementation = StreamingResponseBody.class))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "406",
                    description = "Accept 不允许 SSE。允许 JSON 时返回标准错误包络，其余返回空响应体",
                    headers = @Header(name = HttpHeaders.ACCEPT, description = "端点支持 text/event-stream")),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "409",
                    description = "requestId 冲突、turn 正在运行或会话已失效",
                    headers = {
                            @Header(
                                    name = "X-Cognition-Error",
                                    description = "稳定的 Sidecar 错误原因，例如 chat_turn_in_progress"),
                            @Header(
                                    name = "Retry-After",
                                    description = "Sidecar 依据数据库 lease 计算的重试等待秒数")
                    }),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "429",
                    description = "当前用户活动流并发上限已满"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "504",
                    description = "对话处理期限已耗尽",
                    headers = @Header(name = COGNITION_ERROR_HEADER,
                            description = "cognition_deadline_exceeded")),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503",
                    description = "Sidecar 连接或服务失败")
    })
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> streamChatSession(@Valid @RequestBody ChatRequest request,
                                                                  HttpServletRequest servletRequest,
                                                                  HttpServletResponse servletResponse) {
        if (request == null || request.getMessage() == null || request.getMessage().isBlank()
                || request.getRequestId() == null || request.getRequestId().isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        Long userId = requireAuthenticatedUserId();
        CognitionPyClient.PrincipalContext principal = principalContext(
                userId, request.getRequestId(), CognitionPrincipalScope.CHAT);
        try {
            return withChatWaitBudget(request.getMaxWaitMs(),
                    () -> openChatStream(request, userId, principal, servletRequest, servletResponse));
        } catch (CognitionRequestBudget.Expired expired) {
            return chatDeadlineExceeded().build();
        } catch (CognitionPyClient.CognitionPyException exception) {
            log.error("Python 认知 Sidecar [对话流] 调用失败: status={}, reason={}",
                    exception.getStatusCode(), exceptionType(exception));
            int status = isCognitionDeadlineExceeded(exception) ? 504 : safeStreamStatus(exception.getStatusCode());
            ResponseEntity.BodyBuilder response = ResponseEntity.status(status);
            if (exception.getReason() != null) {
                response.header(COGNITION_ERROR_HEADER, exception.getReason());
            }
            if (exception.getRetryAfter() != null) {
                response.header("Retry-After", exception.getRetryAfter());
            }
            return response.build();
        }
    }

    private ResponseEntity<StreamingResponseBody> openChatStream(
            ChatRequest request, Long userId, CognitionPyClient.PrincipalContext principal,
            HttpServletRequest servletRequest, HttpServletResponse servletResponse) {
        CognitionStreamAdmissionGuard.Permit permit = streamAdmissionGuard.tryAcquire(userId);
        if (permit == null) {
            return ResponseEntity.status(429).build();
        }
        try {
            var upstream = postStreamToPy(
                    pythonPath("/api/cognition/chat/stream"), chatPayload(request, userId), principal);
            StreamingResponseBody body = CognitionStreamResponse.attach(
                    servletRequest, servletResponse, cognitionPyClient, upstream.body(), permit);
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_EVENT_STREAM)
                    .header("Cache-Control", "no-cache")
                    .header("X-Accel-Buffering", "no")
                    .body(body);
        } catch (RuntimeException exception) {
            permit.close();
            throw exception;
        }
    }

    private static Map<String, Object> chatPayload(ChatRequest request, Long userId) {
        Map<String, Object> payload = new HashMap<>(8);
        payload.put("sessionId", request.getSessionId());
        payload.put("symbol", request.getSymbol() != null ? request.getSymbol() : "BTC-USDT");
        payload.put("query", request.getMessage());
        payload.put("requestId", request.getRequestId());
        payload.put("mode", request.getMode() != null ? request.getMode() : "agent");
        putContext(payload, request);
        // 兼容旧版 sidecar 字段；启用签名密钥后 Python 只采信主体上下文头。
        payload.put("userId", userId);
        return payload;
    }

    private static <T> T withChatWaitBudget(Long maxWaitMs, Supplier<T> call) {
        if (maxWaitMs == null) {
            return call.get();
        }
        // 为 Python 清理保留 10 秒，为结果传输保留 5 秒。
        if (maxWaitMs <= CHAT_WAIT_RESERVE_MS) {
            throw new CognitionRequestBudget.Expired();
        }
        long workMs = Math.min(maxWaitMs - CHAT_WAIT_RESERVE_MS, Duration.ofNanos(Long.MAX_VALUE).toMillis());
        return CognitionRequestBudget.forInvocation(Duration.ofMillis(workMs)).run(call);
    }

    private static boolean isCognitionDeadlineExceeded(CognitionPyClient.CognitionPyException exception) {
        return exception.getStatusCode() == 504
                && CognitionRequestBudget.DEADLINE_EXCEEDED_CODE.equals(exception.getReason());
    }

    private static ResponseEntity.BodyBuilder chatDeadlineExceeded() {
        return ResponseEntity.status(504)
                .header(COGNITION_ERROR_HEADER, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE);
    }

    private static ResponseEntity<ApiResponse<JsonNode>> chatDeadlineExceededJson() {
        return chatDeadlineExceeded().body(ApiResponse.error(504, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE));
    }

    private static int safeStreamStatus(int upstreamStatus) {
        return switch (upstreamStatus) {
            case 400, 404, 409, 422, 429 -> upstreamStatus;
            default -> 503;
        };
    }

    @GetMapping("/chat/sessions")
    public ApiResponse<JsonNode> listSessions() {
        Long userId = requireAuthenticatedUserId();
        CognitionPyClient.PrincipalContext principal = principalContext(
                userId, UUID.randomUUID().toString(), CognitionPrincipalScope.SESSIONS);
        return forwardToPy(
                () -> getFromPy(pythonPath("/api/cognition/chat/sessions"), principal), "会话列表");
    }

    /**
     * 获取指定会话的历史对话详情（按 userId 校验归属，转发 Python Sidecar）。
     */
    @GetMapping("/chat/sessions/{sessionId}/messages")
    public ApiResponse<JsonNode> getSessionMessages(@PathVariable("sessionId") String sessionId) {
        requireValidSessionId(sessionId);
        Long userId = requireAuthenticatedUserId();
        CognitionPyClient.PrincipalContext principal = principalContext(
                userId, UUID.randomUUID().toString(), CognitionPrincipalScope.SESSIONS);
        return forwardToPy(
                () -> getFromPy(
                        pythonPath("/api/cognition/chat/sessions/{sessionId}/messages",
                                Map.of("sessionId", sessionId)), principal),
                "会话消息");
    }

    /**
     * 级联删除指定会话及其关联消息/步骤（按 userId 校验归属，转发 Python Sidecar）。
     */
    @DeleteMapping("/chat/sessions/{sessionId}")
    public ResponseEntity<ApiResponse<JsonNode>> deleteSession(@PathVariable("sessionId") String sessionId) {
        requireValidSessionId(sessionId);
        Long userId = requireAuthenticatedUserId();
        CognitionPyClient.PrincipalContext principal = principalContext(
                userId, UUID.randomUUID().toString(), CognitionPrincipalScope.SESSIONS);
        return forwardToPyPreservingConflict(
                () -> deleteFromPy(pythonPath("/api/cognition/chat/sessions/{sessionId}",
                        Map.of("sessionId", sessionId)), principal),
                "删除会话", false);
    }

    private static String pythonPath(String javaPath) {
        return CognitionRouteOwnership.require(javaPath).pythonPath();
    }

    private static String pythonPath(String javaPath, Map<String, String> pathVariables) {
        return CognitionRouteOwnership.require(javaPath).pythonPath(pathVariables);
    }

    private CognitionPyClient.PrincipalContext principalContext(
            Long userId, String requestId, CognitionPrincipalScope scope) {
        if (userId == null) {
            throw BusinessException.unauthenticated("缺少有效登录用户上下文");
        }
        return CognitionPyClient.PrincipalContext.user(
                userId, CurrentUserContext.requireTenantId(), requestId, scope);
    }

    private JsonNode postToPy(String path, Object payload,
            CognitionPyClient.PrincipalContext principal) throws CognitionPyClient.CognitionPyException {
        return cognitionPyClient.isPrincipalSigningConfigured()
                ? cognitionPyClient.post(path, payload, principal)
                : cognitionPyClient.post(path, payload);
    }

    private HttpResponse<java.io.InputStream> postStreamToPy(String path, Object payload,
            CognitionPyClient.PrincipalContext principal) throws CognitionPyClient.CognitionPyException {
        return cognitionPyClient.isPrincipalSigningConfigured()
                ? cognitionPyClient.postStream(path, payload, principal)
                : cognitionPyClient.postStream(path, payload);
    }

    private JsonNode getFromPy(String path, CognitionPyClient.PrincipalContext principal)
            throws CognitionPyClient.CognitionPyException {
        return cognitionPyClient.isPrincipalSigningConfigured()
                ? cognitionPyClient.get(path, principal)
                : cognitionPyClient.get(path);
    }

    private JsonNode deleteFromPy(String path, CognitionPyClient.PrincipalContext principal)
            throws CognitionPyClient.CognitionPyException {
        return cognitionPyClient.isPrincipalSigningConfigured()
                ? cognitionPyClient.delete(path, principal)
                : cognitionPyClient.delete(path);
    }

    /** 统一的 Python Sidecar 转发包装：保留安全客户端状态，其余异常收敛为 503。 */
    private ResponseEntity<ApiResponse<JsonNode>> forwardToPyPreservingConflict(
            PyCall call, String action, boolean preserveChatDeadline) {
        try {
            return ResponseEntity.ok(ApiResponse.success(call.execute()));
        } catch (CognitionRequestBudget.Expired expired) {
            return chatDeadlineExceededJson();
        } catch (CognitionPyClient.CognitionPyException e) {
            log.error("Python 认知 Sidecar [{}] 调用失败: status={}, reason={}",
                    action, e.getStatusCode(), exceptionType(e));
            if (preserveChatDeadline && isCognitionDeadlineExceeded(e)) {
                return chatDeadlineExceededJson();
            }
            int status = safeStreamStatus(e.getStatusCode());
            ResponseEntity.BodyBuilder response = ResponseEntity.status(status);
            if (e.getRetryAfter() != null) {
                response.header("Retry-After", e.getRetryAfter());
            }
            return response.body(ApiResponse.error(status, status == 503
                    ? "认知服务暂不可用，请稍后重试"
                    : safeClientReason(e)));
        }
    }

    private static String safeClientReason(CognitionPyClient.CognitionPyException exception) {
        return exception.getReason() != null
                ? exception.getReason()
                : "cognition_request_rejected";
    }

    /**
     * 对话是否降级为模板写在信封（与 Why 同一口径）；data 内的 isTemplateFallback 保留一个版本。
     * Sidecar 没有给出该标记时不猜。
     */
    private static void markChatSource(ApiResponse<JsonNode> body) {
        JsonNode data = body.getData().has("data") ? body.getData().get("data") : body.getData();
        JsonNode flag = data.path("isTemplateFallback");
        if (!flag.isBoolean()) {
            return;
        }
        if (flag.booleanValue()) {
            JsonNode reason = data.path("fallbackReason");
            body.withFallbackMetadata(SOURCE_FALLBACK, reason.isTextual() ? reason.textValue() : null);
        } else {
            body.withFallbackMetadata(SOURCE_SIDECAR, null);
        }
    }

    /** 仅将服务端已接收的 Sidecar 响应写入 Agent 质量事实。 */
    private void recordServerAgentResponse(ChatRequest request, JsonNode response, long tenantId) {
        JsonNode data = response.has("data") ? response.get("data") : response;
        if (data == null || !data.isObject()) {
            return;
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("source", "SERVER_AGENT");
        extra.put("sessionId", request.getSessionId());
        extra.put("requestId", request.getRequestId());
        extra.put("grounded", data.path("grounded").asBoolean(false));
        extra.put("evidenceCount", data.path("evidenceCount").asInt(0));
        extra.put("decisionTraceId", data.path("decisionTraceId").asText(null));
        extra.put("decisionTriggerTimestamp", data.path("decisionTriggerTimestamp").asLong(0L));
        kpiEventService.recordEvent(
                "agent_chat_response", request.getRequestId(), request.getSymbol(), null,
                System.currentTimeMillis(), extra, tenantId);
    }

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
        @Size(max = 64)
        private String symbol;
        @NotBlank
        @Size(max = 4_000)
        private String rule;
    }

    /**
     * Python 编译自然语言，Java 校验 IR v2；不可用时明确失败。
     */
    @PostMapping("/cep/compile")
    @RecordDecision(actionType = "CEP_CHANGE")
    public ApiResponse<String> compileCepRule(@Valid @RequestBody CepCompileRequest request) {
        String symbol = request.getSymbol();
        log.info("自然语言规则编译请求: symbol={}, ruleLength={}", symbol,
                request.getRule() == null ? 0 : request.getRule().length());
        String compiledJson = cepRuleCompiler.compile(request.getRule(), symbol);
        return ApiResponse.success(compiledJson);
    }

    @Data
    public static class CepDryRunRequest {
        @NotBlank
        @Size(max = 64_000)
        private String compiledRuleJson;
    }

    /**
     * 对实际可观测 K 线窗口执行受限的 1–2 步确定性 CEP 近似评估。
     */
    @PostMapping("/cep/dryrun")
    public ApiResponse<CepRuleDryRunService.CepDryRunResult> dryRunCepRule(
            @Valid @RequestBody CepDryRunRequest request) {
        log.info("规则 Dry-run 诊断回放请求");
        CepRuleDryRunService.CepDryRunResult result = cepRuleDryRunService.dryRun(request.getCompiledRuleJson());
        return ApiResponse.success(result);
    }

    @Data
    public static class SandboxReplayRequest {
        @NotBlank
        @Size(max = 64)
        private String symbol;
        @NotBlank
        @Size(max = 64)
        private String targetTime;
        @NotBlank
        @Size(max = 256)
        private String excludeWhaleTxHash;
    }

    /**
     * What-If 反事实模拟沙箱接口：模拟排除指定鲸鱼大单时价格与 RSI 量化指标的双轨收敛偏差
     */
    @PostMapping("/sandbox/replay")
    @RecordDecision(actionType = "REPLAY_RUN")
    public ApiResponse<CounterfactualReplayService.ReplayResult> replayCounterfactual(
            @Valid @RequestBody SandboxReplayRequest request) {
        String symbol = request.getSymbol().trim().toUpperCase(java.util.Locale.ROOT);
        String txHash = request.getExcludeWhaleTxHash();
        log.info("What-If 反事实模拟沙箱请求: symbol={}, targetTime={}, excludeHashPresent={}, excludeHashLength={}",
                symbol, request.getTargetTime(), txHash != null && !txHash.isBlank(),
                txHash == null ? 0 : txHash.length());
        CounterfactualReplayService.ReplayResult result = counterfactualReplayService.replay(symbol, request.getTargetTime(), request.getExcludeWhaleTxHash());
        return ApiResponse.success(result);
    }

    @Data
    public static class ShareReplayRequest {
        @Size(max = 160)
        private String title;
        @Size(max = 4_000)
        private String description;
        @Size(max = 64)
        private String symbol;
        @Size(max = 64)
        private String eventTime; // ISO-8601；无时区值按 UTC 业务时间解释。
        @Size(max = 8_000)
        private String mutationSpec;
        @Size(max = 8_000)
        private String postOutcomeAnalysis;
    }

    /**
     * 匿名分享反事实 What-If 回放至公共画廊
     */
    @PostMapping("/sandbox/share")
    public ApiResponse<String> shareReplay(@Valid @RequestBody ShareReplayRequest request) {
        Long userId = requireAuthenticatedUserId();
        log.info("分享反事实回放请求: userId={}, titleLength={}, symbol={}",
                userId, request.getTitle() == null ? 0 : request.getTitle().length(), request.getSymbol());
        LocalDateTime eventTime = parseEventTime(request.getEventTime());

        String sharedId = replayShareService.shareReplay(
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
        long userId = requireAuthenticatedUserId();
        log.info("点赞公共画廊回放记录: id={}", id);
        boolean success = replayShareService.likeReplay(id, userId);
        return ApiResponse.success(success);
    }

    /**
     * 数据质量异常因果诊断接口 (3.1)。
     */
    @PostMapping("/diagnose")
    public ApiResponse<DqDiagnoseResponse> diagnoseDqAnomalies(@Valid @RequestBody DqDiagnoseRequest request) {
        log.info("接收到数据质量因果自愈诊断请求: symbol={}, source={}, total={}",
                request.getSymbol(), request.getSource(), request.getTotalCount());
        return ApiResponse.success(dqDiagnosisService.diagnose(request));
    }

    // ══════════════════════════════════════════════════════════
    // 运维诊断、用户看板与 Flink 扩缩容建议接口。
    // ══════════════════════════════════════════════════════════

    @Data
    public static class OpsDiagnoseRequest {
        @NotBlank
        @Size(max = 64)
        private String serviceName;
        @Size(max = 8_000)
        private String errorMessage;
        @Size(max = 16_000)
        private String stackTrace;
    }

    /**
     * 手动触发 Ops Copilot 故障归因分析接口 (3.4)
     */
    @PostMapping("/ops/diagnose")
    public ApiResponse<OpsCopilotService.DiagnosisResult> diagnoseOps(
            @Valid @RequestBody OpsDiagnoseRequest request) {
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
        @Size(max = 100)
        private List<FlinkScalingAdvisor.MacroCalendarEvent> events;
        @Min(1)
        @Max(64)
        private int currentParallelism;
        @Min(1)
        @Max(64)
        private int slotsPerTaskManager;
    }

    /**
     * Flink 预测性智能化弹性扩缩容容量建议接口 (3.8)
     */
    @PostMapping("/scaling/suggestions")
    public ApiResponse<FlinkScalingAdvisor.ScalingSuggestion> getScalingSuggestions(
            @Valid @RequestBody ScalingSuggestionsRequest request) {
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

    /**
     * 手动触发或查询月度个人复盘诊断报告接口
     *
     * @param year   年份
     * @param month  月份
     * @return 报告 Markdown 串
     */
    @PostMapping("/report/monthly")
    public ApiResponse<String> generateMonthlyReport(
            @RequestParam("year") int year,
            @RequestParam("month") int month) {
        Long userId = requireAuthenticatedUserId();
        var principal = new DecisionPrincipal(CurrentUserContext.requireTenantId(), userId);
        String report = monthlyReviewService.generateMonthlyReport(principal, year, month);
        return ApiResponse.success(report);
    }

    private Long requireAuthenticatedUserId() {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("缺少有效登录用户上下文");
        }
        return userId;
    }

    private LocalDateTime parseEventTime(String rawEventTime) {
        if (rawEventTime == null || rawEventTime.isBlank()) {
            throw BusinessException.badRequest("eventTime 不能为空");
        }
        String normalized = rawEventTime.trim().replace(' ', 'T');
        try {
            return java.time.OffsetDateTime.parse(normalized)
                    .withOffsetSameInstant(java.time.ZoneOffset.UTC)
                    .toLocalDateTime();
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDateTime.parse(normalized);
            } catch (DateTimeParseException invalid) {
                throw BusinessException.badRequest("eventTime 必须为 ISO-8601 日期时间");
            }
        }
    }

    private static void requireValidSessionId(String sessionId) {
        if (sessionId == null || !SESSION_ID_PATTERN.matcher(sessionId).matches()) {
            throw BusinessException.badRequest("sessionId 必须为 8-64 位安全标识符");
        }
    }

    private static String exceptionType(Throwable failure) {
        return failure == null ? "UnknownFailure" : failure.getClass().getSimpleName();
    }
}
