package com.crypto.api.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.logging.CognitionKpiResponse;
import com.crypto.cognition.logging.FeedbackLogger;
import com.crypto.cognition.logging.FeedbackRequest;
import com.crypto.cognition.why.WhyEngineService;
import com.crypto.cognition.why.model.WhyResponse;
import com.crypto.common.entity.AlertRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;

/**
 * 认知层因果推断与追因控制器
 * <p>
 * 提供认知追因服务 REST API 接口，对突发预警或异常事件执行因果推理分析并构建叙事报告。
 * 同时支持用户风控决策反馈收集以及 MTTD 中位决策耗时等 KPI 报表统计。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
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

    public CognitionController(
            WhyEngineService whyEngineService,
            AlertService alertService,
            AlertRecordMapper alertRecordMapper,
            ObjectMapper objectMapper,
            FeedbackLogger feedbackLogger,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.whyEngineService = whyEngineService;
        this.alertService = alertService;
        this.alertRecordMapper = alertRecordMapper;
        this.objectMapper = objectMapper;
        this.feedbackLogger = feedbackLogger;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /**
     * 对指定预警记录执行 Why-Engine 深度追因分析并返回结构化因果叙事结果。
     * <p>
     * 传入的 alertId 可以是数据库主键 Long ID，也可以是字符串类型的唯一标识 UUID。
     * 系统会自动进行路由查询，将实体映射为证据图谱触发事件，执行完整的 6 阶段防御推理计算。
     * </p>
     *
     * @param alertId 预警 ID (数据库 Long id 或 字符 UUID)
     * @return 统一 ApiResponse 包裹的结构化因果叙事 WhyResponse 实体
     */
    @GetMapping("/why/{alertId}")
    public ApiResponse<WhyResponse> getWhyAnalysis(@PathVariable("alertId") String alertId) {
        log.info("接收到 Why-Engine 追因分析请求，alertId={}", alertId);

        AlertRecord alert = null;
        try {
            Long id = Long.parseLong(alertId);
            alert = alertService.getAlertById(id);
        } catch (NumberFormatException e) {
            // 如果不是数字，说明是 String 格式的 alertId UUID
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

        // 将 AlertRecord DTO 映射为 MarketEvent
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

        // 调用 Why-Engine 因果叙事分析服务
        WhyResponse whyResponse = whyEngineService.analyze(trigger);

        // 如果推理产生叙事且分析成功，异步更新回主库的 explanation 中做备份缓存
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
     *
     * @param request 反馈请求 DTO
     * @return 统一 ApiResponse 包裹的 Void
     */
    @PostMapping("/feedback")
    public ApiResponse<Void> submitFeedback(@RequestBody FeedbackRequest request) {
        log.info("接收到风控决策反馈上报请求: alertId={}, action={}", request.getAlertId(), request.getDecisionAction());
        feedbackLogger.logFeedbackAsync(request);
        return ApiResponse.success(null);
    }

    /**
     * 获取追因决策的 KPI 指标报告（包括中位决策耗时 MTTD）。
     *
     * @return 统一 ApiResponse 包裹的 CognitionKpiResponse 实体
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
            // 发生异常时返回全零实体，确保高可用与高容错性
            return ApiResponse.success(CognitionKpiResponse.builder()
                    .mttdMs(0)
                    .totalDecisions(0)
                    .acceptCount(0)
                    .rejectCount(0)
                    .holdCount(0)
                    .build());
        }
    }
}
