package com.crypto.cognition.logging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 决策行为日志（MySQL）服务类。
 * <p>
 * 高速、异步地将用户决策动作（CEP_CHANGE, SIGNAL_VERDICT, REPLAY_RUN）
 * 及其相关的特征快照写入 MySQL 的 {@code decision_journals} 表。
 * </p>
 *
 * @author Qingyang Han
 * @author Antigravity
 * @since 1.0.0
 */
@Slf4j
@Service
public class DecisionJournalService {

    private static final String INSERT_SQL =
            "INSERT INTO decision_journals (id, user_id, action_type, action_detail, feature_snapshot) " +
            "VALUES (?, ?, ?, ?, ?)";

    private final JdbcTemplate mysqlJdbcTemplate;

    public DecisionJournalService(@Qualifier("mysqlJdbcTemplate") JdbcTemplate mysqlJdbcTemplate) {
        this.mysqlJdbcTemplate = mysqlJdbcTemplate;
    }

    /**
     * 异步记录用户决策行为日志。
     *
     * @param userId          用户 ID
     * @param actionType      动作类型（CEP_CHANGE / SIGNAL_VERDICT / REPLAY_RUN）
     * @param actionDetail    动作详情描述（JSON 文本或长字符串）
     * @param featureSnapshot 发生该动作时的系统特征快照（JSON 文本）
     */
    public void recordAsync(Long userId, String actionType, String actionDetail, String featureSnapshot) {
        if (userId == null) {
            log.warn("拒绝记录空的 userId 的决策行为日志");
            return;
        }

        CompletableFuture.runAsync(() -> {
            try {
                String id = UUID.randomUUID().toString().replace("-", "");
                mysqlJdbcTemplate.update(INSERT_SQL,
                        id,
                        userId,
                        actionType,
                        actionDetail != null ? actionDetail : "",
                        featureSnapshot != null ? featureSnapshot : "");

                log.info("决策日志记录成功: id={}, userId={}, actionType={}", id, userId, actionType);
            } catch (Exception e) {
                log.error("写入 MySQL 决策日志表失败: {}", e.getMessage(), e);
            }
        });
    }
}
