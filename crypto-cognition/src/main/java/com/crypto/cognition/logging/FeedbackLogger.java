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
            "(alert_id, symbol, alert_time, read_time, decision_time, decision_action, decision_latency_ms, user_feedback, tenant_id) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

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
     * @param event 已校验的反馈事件
     */
    @RecordDecision(actionType = "SIGNAL_VERDICT")
    public void logFeedbackAsync(FeedbackEvent event) {
        try {
            CompletableFuture.runAsync(() -> {
                try {
                    long latencyMs = Duration.between(event.alertTime(), event.decisionTime()).toMillis();
                    clickHouseJdbcTemplate.update(INSERT_SQL,
                            event.alertId(),
                            event.symbol(),
                            event.alertTime(),
                            event.readTime(),
                            event.decisionTime(),
                            event.decisionAction().name(),
                            latencyMs,
                            event.userFeedback(),
                            event.tenantId());

                    log.info("认知反馈已写入: alertId={}, symbol={}, action={}, latencyMs={}",
                            event.alertId(), event.symbol(), event.decisionAction(), latencyMs);
                } catch (Exception e) {
                    log.warn("认知反馈写入失败: alertId={}, failureType={}",
                            event.alertId(), e.getClass().getSimpleName());
                }
            }, asyncExecutor);
        } catch (RejectedExecutionException e) {
            log.warn("认知反馈写入队列已满: alertId={}", event.alertId());
            throw e;
        }
    }
}
