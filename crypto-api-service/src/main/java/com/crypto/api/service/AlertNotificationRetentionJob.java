package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.function.Supplier;

/**
 * C-09：通知投递与输入事件回执的保留策略。只删已结束的投递（送达、已读、跳过、死信），待发与失败的照常留给重试；
 * 回执按创建时间过期（保留期长于 Kafka 重放窗口，重放仍能去重）。按批删除，避免长事务锁表；数据库故障上抛。
 */
@Slf4j
@Service
public class AlertNotificationRetentionJob {

    static final String JOB_NAME = "alert-notification-retention";
    static final int BATCH = 5000;
    private static final int MAX_BATCHES = 200;

    public record Outcome(long deliveries, long receipts) {
    }

    private final JdbcTemplate jdbc;
    private final NotificationProperties properties;
    private final ScheduledJobCoordinator coordinator;
    private final Supplier<LocalDateTime> clock;

    @Autowired
    public AlertNotificationRetentionJob(@Qualifier("mysqlJdbcTemplate") JdbcTemplate jdbc,
            NotificationProperties properties, ScheduledJobCoordinator coordinator) {
        this(jdbc, properties, coordinator, DateTimeUtil::nowUtc);
    }

    AlertNotificationRetentionJob(JdbcTemplate jdbc, NotificationProperties properties,
            ScheduledJobCoordinator coordinator, Supplier<LocalDateTime> clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.coordinator = coordinator;
        this.clock = clock;
    }

    @Scheduled(cron = "${crypto.notification.retention-cron:0 17 3 * * *}", zone = "UTC")
    public void purge() {
        coordinator.run(JOB_NAME, () -> {
            Outcome outcome = purgeNow();
            if (outcome.deliveries() > 0 || outcome.receipts() > 0) {
                log.info("通知保留策略已清理: deliveries={}, receipts={}", outcome.deliveries(), outcome.receipts());
            }
        });
    }

    Outcome purgeNow() {
        LocalDateTime now = clock.get();
        long deliveries = deleteInBatches("DELETE FROM alert_notification_deliveries "
                + "WHERE delivery_status IN ('DELIVERED', 'READ', 'SKIPPED', 'DEAD_LETTER') AND created_at < ? LIMIT " + BATCH,
                now.minusDays(properties.getRetentionDays()));
        long receipts = deleteInBatches("DELETE FROM alert_ingestion_receipts WHERE created_at < ? LIMIT " + BATCH,
                now.minusDays(properties.getReceiptRetentionDays()));
        return new Outcome(deliveries, receipts);
    }

    private long deleteInBatches(String sql, LocalDateTime before) {
        long total = 0;
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            int deleted = jdbc.update(sql, new Object[] {before});
            total += deleted;
            if (deleted < BATCH) {
                return total;
            }
        }
        log.warn("保留策略单次清理达到批次上限，余下的留到下次: sql={}", sql);
        return total;
    }
}
