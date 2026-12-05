package com.crypto.cognition.logging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * 决策行为日志（MySQL）服务类。
 * <p>
 * 高速、异步地将用户决策动作（CEP_CHANGE, SIGNAL_VERDICT, REPLAY_RUN）
 * 及其相关的特征快照写入 MySQL 的 {@code decision_journals} 表。
 * </p>
 *
 */
@Slf4j
@Service
public class DecisionJournalService {

    private static final String INSERT_SQL =
            "INSERT INTO decision_journals (id, tenant_id, user_id, action_type, action_detail, feature_snapshot, created_at) " +
            "VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP())";

    private final JdbcTemplate mysqlJdbcTemplate;
    private final Executor asyncExecutor;

    @Autowired
    public DecisionJournalService(
            @Qualifier("mysqlJdbcTemplate") JdbcTemplate mysqlJdbcTemplate,
            @Qualifier("cognitionAsyncExecutor") Executor asyncExecutor) {
        this.mysqlJdbcTemplate = mysqlJdbcTemplate;
        this.asyncExecutor = asyncExecutor;
    }

    /** 兼容独立单元测试和非 Spring 宿主；生产由有界 Bean 执行。 */
    public DecisionJournalService(@Qualifier("mysqlJdbcTemplate") JdbcTemplate mysqlJdbcTemplate) {
        this(mysqlJdbcTemplate, Runnable::run);
    }

    /**
     * 异步记录用户决策行为日志。
     *
     * @param principal       决策时的认证归属
     * @param actionType      动作类型（CEP_CHANGE / SIGNAL_VERDICT / REPLAY_RUN）
     * @param actionDetail    动作详情描述（JSON 文本或长字符串）
     * @param featureSnapshot 发生该动作时的系统特征快照（JSON 文本）
     */
    public void recordAsync(DecisionPrincipal principal, String actionType, String actionDetail, String featureSnapshot) {
        if (principal == null) {
            log.warn("决策日志缺少认证归属: actionType={}", actionType);
            return;
        }

        try {
            CompletableFuture.runAsync(() -> {
                try {
                    String id = UUID.randomUUID().toString().replace("-", "");
                    mysqlJdbcTemplate.update(INSERT_SQL,
                            id,
                            principal.tenantId(),
                            principal.userId(),
                            actionType,
                            actionDetail != null ? actionDetail : "",
                            featureSnapshot != null ? featureSnapshot : "");

                    log.info("决策日志记录成功: id={}, tenantId={}, userId={}, actionType={}",
                            id, principal.tenantId(), principal.userId(), actionType);
                } catch (Exception e) {
                    log.error("决策日志写入失败: tenantId={}, userId={}, actionType={}, failureType={}",
                            principal.tenantId(), principal.userId(), actionType, e.getClass().getSimpleName());
                }
            }, asyncExecutor);
        } catch (RejectedExecutionException e) {
            log.warn("决策日志队列已满，丢弃本次异步记录: actionType={}", actionType);
        }
    }
}
