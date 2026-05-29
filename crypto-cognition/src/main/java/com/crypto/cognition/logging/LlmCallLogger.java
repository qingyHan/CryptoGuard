package com.crypto.cognition.logging;

import com.crypto.cognition.llm.LlmRequest;
import com.crypto.cognition.llm.LlmResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;

/**
 * LLM 调用审计日志记录器。
 * <p>
 * 将每次 LLM 调用的关键指标异步写入 ClickHouse {@code cog_llm_call_log} 表。
 * 异步写入避免阻塞主调用路径。
 * </p>
 */
@Slf4j
@Component
public class LlmCallLogger {

    private static final String INSERT_SQL =
            "INSERT INTO cog_llm_call_log " +
            "(correlation_id, purpose, model, tokens_in, tokens_out, latency_ms, status, cost_usd) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    /** 粗略的 Token 成本估算：$15 / 1M tokens（Claude Sonnet 级别） */
    private static final double COST_PER_TOKEN = 15.0 / 1_000_000;

    private final JdbcTemplate clickHouseJdbcTemplate;

    public LlmCallLogger(JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    /**
     * 异步记录一次 LLM 调用日志。
     *
     * @param request  调用请求
     * @param response 调用响应
     * @param status   调用状态（SUCCESS / CACHE_HIT / FALLBACK_SECONDARY / FALLBACK_TEMPLATE / BUDGET_EXCEEDED）
     */
    public void logAsync(LlmRequest request, LlmResponse response, String status) {
        CompletableFuture.runAsync(() -> {
            try {
                String purpose = request.getPurpose() != null ? request.getPurpose().getCode() : "unknown";
                double costUsd = (response.getTokensIn() + response.getTokensOut()) * COST_PER_TOKEN;

                clickHouseJdbcTemplate.update(INSERT_SQL,
                        response.getCorrelationId(),
                        purpose,
                        response.getModel(),
                        response.getTokensIn(),
                        response.getTokensOut(),
                        response.getLatencyMs(),
                        status,
                        costUsd);

                log.debug("LLM 调用日志已写入: 关联ID={}, 目的={}, 模型={}, 状态={}, 延迟={}ms, 费用=${}",
                        response.getCorrelationId(), purpose, response.getModel(),
                        status, response.getLatencyMs(), String.format("%.6f", costUsd));
            } catch (Exception e) {
                log.warn("LLM 调用日志写入失败（不影响主流程）: {}", e.getMessage());
            }
        });
    }
}
