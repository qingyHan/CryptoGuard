package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Periodically retries failed external alert notification deliveries when enabled.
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
    public void retryFailedExternalDeliveries() {
        if (!properties.isRetryEnabled()) {
            return;
        }
        scheduledJobCoordinator.run(JOB_NAME, this::retryFailedExternalDeliveriesInternal);
    }

    private void retryFailedExternalDeliveriesInternal() {
        Map<String, Object> result = routingService.retryFailedDeliveries(
                null, null, properties.getRetryBatchLimit());
        if (((Number) result.getOrDefault("scanned", 0)).intValue() > 0) {
            log.info("external alert notification retry completed: {}", result);
        }
    }
}
