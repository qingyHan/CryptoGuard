package com.crypto.api.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.ChatMessage;
import com.crypto.cognition.agent.model.ChatSession;
import com.crypto.cognition.agent.orchestrator.AgentOrchestrator;
import com.crypto.cognition.agent.store.PgChatSessionStore;
import com.crypto.cognition.cep.CepRuleCompiler;
import com.crypto.cognition.cep.FlinkDryRunService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.logging.CognitionKpiResponse;
import com.crypto.cognition.logging.FeedbackLogger;
import com.crypto.cognition.logging.FeedbackRequest;
import com.crypto.cognition.sandbox.CounterfactualReplayService;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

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
@RequestMapping("/api/v2/cognition")
public class CognitionController {

    private final WhyEngineService whyEngineService;
    private final AlertService alertService;
    private final AlertRecordMapper alertRecordMapper;
    private final ObjectMapper objectMapper;
    private final FeedbackLogger feedbackLogger;
    private final JdbcTemplate clickHouseJdbcTemplate;

    // Phase 2 新增注入服务
    private final AgentOrchestrator agentOrchestrator;
    private final PgChatSessionStore pgChatSessionStore;
    private final CepRuleCompiler cepRuleCompiler;
    private final FlinkDryRunService flinkDryRunService;
    private final CounterfactualReplayService counterfactualReplayService;

    @Autowired
    public CognitionController(
            WhyEngineService whyEngineService,
            AlertService alertService,
            AlertRecordMapper alertRecordMapper,
            ObjectMapper objectMapper,
            FeedbackLogger feedbackLogger,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            AgentOrchestrator agentOrchestrator,
            PgChatSessionStore pgChatSessionStore,
            CepRuleCompiler cepRuleCompiler,
            FlinkDryRunService flinkDryRunService,
            CounterfactualReplayService counterfactualReplayService) {
        this.whyEngineService = whyEngineService;
        this.alertService = alertService;
        this.alertRecordMapper = alertRecordMapper;
        this.objectMapper = objectMapper;
        this.feedbackLogger = feedbackLogger;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.agentOrchestrator = agentOrchestrator;
        this.pgChatSessionStore = pgChatSessionStore;
        this.cepRuleCompiler = cepRuleCompiler;
        this.flinkDryRunService = flinkDryRunService;
        this.counterfactualReplayService = counterfactualReplayService;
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

        return ApiResponse.success(whyResponse);
    }

    /**
     * 上报风控决策反馈埋点日志。
     */
    @PostMapping("/feedback")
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
    public ApiResponse<ChatMessage> runChatSession(@RequestBody ChatRequest request) {
        String sessionId = request.getSessionId();
        if (sessionId == null || sessionId.isBlank()) {
            sessionId = UUID.randomUUID().toString();
        }
        String symbol = request.getSymbol() != null ? request.getSymbol() : "BTCUSDT";

        log.info("接收到多轮对话请求: sessionId={}, symbol={}, content='{}'", sessionId, symbol, request.getMessage());

        // 1. 初始化或保存 Session 状态
        ChatSession session = ChatSession.builder()
                .sessionId(sessionId)
                .symbol(symbol)
                .createdAt(LocalDateTime.now())
                .build();
        pgChatSessionStore.saveSession(session);

        // 2. 持久化用户的 Message
        ChatMessage userMsg = ChatMessage.builder()
                .messageId(UUID.randomUUID().toString())
                .sessionId(sessionId)
                .sender("user")
                .content(request.getMessage())
                .viewSpec("{}")
                .steps(new ArrayList<>())
                .createdAt(LocalDateTime.now())
                .build();
        pgChatSessionStore.saveMessage(userMsg);

        // 3. 读取历史上下文
        List<ChatMessage> history = pgChatSessionStore.getMessagesBySession(sessionId);

        // 4. 构造智能体运行上下文护栏参数
        AgentContext ctx = AgentContext.builder()
                .correlationId(sessionId)
                .maxSteps(8)
                .tokenBudget(45000)
                .build();

        // 5. 执行 ReAct 循环推理大脑
        ChatMessage agentMsg = agentOrchestrator.runReActLoop(symbol, request.getMessage(), history, ctx);

        // 6. 持久化智能体产生的回复消息与步骤
        pgChatSessionStore.saveMessage(agentMsg);

        return ApiResponse.success(agentMsg);
    }

    /**
     * 获取用户所有历史会话列表
     */
    @GetMapping("/chat/sessions")
    public ApiResponse<List<ChatSession>> listSessions() {
        log.info("获取会话列表请求");
        List<ChatSession> sessions = pgChatSessionStore.listSessions();
        return ApiResponse.success(sessions);
    }

    /**
     * 获取指定会话的历史对话详情
     */
    @GetMapping("/chat/sessions/{sessionId}/messages")
    public ApiResponse<List<ChatMessage>> getSessionMessages(@PathVariable("sessionId") String sessionId) {
        log.info("获取会话对话详情请求: sessionId={}", sessionId);
        List<ChatMessage> messages = pgChatSessionStore.getMessagesBySession(sessionId);
        return ApiResponse.success(messages);
    }

    /**
     * 级联删除指定会话及其关联的所有消息与推理步骤
     */
    @DeleteMapping("/chat/sessions/{sessionId}")
    public ApiResponse<Boolean> deleteSession(@PathVariable("sessionId") String sessionId) {
        log.info("删除会话请求: sessionId={}", sessionId);
        boolean deleted = pgChatSessionStore.deleteSession(sessionId);
        return ApiResponse.success(deleted);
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
    public ApiResponse<CounterfactualReplayService.ReplayResult> replayCounterfactual(@RequestBody SandboxReplayRequest request) {
        String symbol = request.getSymbol() != null ? request.getSymbol() : "BTCUSDT";
        log.info("What-If 反事实模拟沙箱请求: symbol={}, targetTime={}, excludeHash={}",
                symbol, request.getTargetTime(), request.getExcludeWhaleTxHash());
        CounterfactualReplayService.ReplayResult result = counterfactualReplayService.replay(symbol, request.getTargetTime(), request.getExcludeWhaleTxHash());
        return ApiResponse.success(result);
    }
}
