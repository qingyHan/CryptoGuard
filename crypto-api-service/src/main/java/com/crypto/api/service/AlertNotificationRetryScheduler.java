package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 定期恢复已持久化的站内、事件广播和外部渠道失败任务。
 */
@Slf4j
@Service
public class AlertNotificationRetryScheduler {

    static final String JOB_NAME = "alert-notification-retry";

    private final NotificationProperties properties;
    private final AlertNotificationRoutingService routingService;
    private final ScheduledJobCoordinator scheduledJobCoordinator;

    public AlertNotificationRetryScheduler(
            NotificationProperties properties,
            AlertNotificationRoutingService routingService,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this.properties = properties;
        this.routingService = routingService;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
    }

    @Scheduled(fixedDelayString = "${crypto.notification.retryIntervalMs:300000}")
    public void retryFailedDeliveries() {
        if (!properties.isRetryEnabled()) {
            return;
        }
        scheduledJobCoordinator.run(JOB_NAME, this::retryFailedDeliveriesInternal);
    }

    private void retryFailedDeliveriesInternal() {
        Map<String, Object> result = routingService.retryFailedDeliveries(
                null, null, properties.getRetryBatchLimit());
        if (((Number) result.getOrDefault("scanned", 0)).intValue() > 0) {
            log.info("告警通知重试完成: {}", result);
        }
    }
}
