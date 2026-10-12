package com.crypto.cognition.logging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * 风控决策反馈埋点上报日志记录器。
 * <p>
 * 将用户的反馈决策和耗时指标异步写入 ClickHouse {@code cog_feedback_log} 表。
 * 采用 CompletableFuture 异步处理，避免数据库延迟影响前端请求响应。
 * </p>
 */
@Slf4j
@Component
public class FeedbackLogger {

    private static final String INSERT_SQL =
            "INSERT INTO cog_feedback_log " +
            "(alert_id, symbol, alert_time, read_time, decision_time, decision_action, decision_latency_ms, user_feedback) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final Executor asyncExecutor;

    @Autowired
    public FeedbackLogger(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            @Qualifier("cognitionAsyncExecutor") Executor asyncExecutor) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.asyncExecutor = asyncExecutor;
    }

    /** 兼容独立单元测试和非 Spring 宿主；生产由有界 Bean 执行。 */
    public FeedbackLogger(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this(clickHouseJdbcTemplate, Runnable::run);
    }

    /**
     * 异步记录用户决策反馈。
     *
     * @param request 反馈请求 DTO
     */
    public void logFeedbackAsync(FeedbackRequest request) {
        if (request == null) {
            log.warn("拒绝记录空的风控决策反馈请求");
            return;
        }

        try {
            CompletableFuture.runAsync(() -> {
                try {
                    long latencyMs = 0;
                    if (request.getAlertTime() != null && request.getDecisionTime() != null) {
                        latencyMs = Duration.between(request.getAlertTime(), request.getDecisionTime()).toMillis();
                    }

                    clickHouseJdbcTemplate.update(INSERT_SQL,
                            request.getAlertId(),
                            request.getSymbol(),
                            request.getAlertTime(),
                            request.getReadTime(),
                            request.getDecisionTime(),
                            request.getDecisionAction(),
                            latencyMs,
                            request.getUserFeedback());

                    log.info("风控决策反馈已成功异步落库: alertId={}, symbol={}, action={}, latency={}ms",
                            request.getAlertId(), request.getSymbol(), request.getDecisionAction(), latencyMs);
                } catch (Exception e) {
                    log.warn("风控决策反馈写入 ClickHouse 失败（不影响核心交易链路）: {}", e.getMessage());
                }
            }, asyncExecutor);
        } catch (RejectedExecutionException e) {
            log.warn("风控决策反馈队列已满，丢弃本次异步记录: alertId={}", request.getAlertId());
        }
    }
}
