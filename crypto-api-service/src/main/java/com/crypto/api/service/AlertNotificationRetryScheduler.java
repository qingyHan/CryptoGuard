package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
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

    private final NotificationProperties properties;
    private final AlertNotificationRoutingService routingService;

    public AlertNotificationRetryScheduler(
            NotificationProperties properties,
            AlertNotificationRoutingService routingService) {
        this.properties = properties;
        this.routingService = routingService;
    }

    @Scheduled(fixedDelayString = "${crypto.notification.retryIntervalMs:300000}")
    public void retryFailedExternalDeliveries() {
        if (!properties.isRetryEnabled()) {
            return;
        }
        Map<String, Object> result = routingService.retryFailedDeliveries(
                null, null, properties.getRetryBatchLimit());
        if (((Number) result.getOrDefault("scanned", 0)).intValue() > 0) {
            log.info("external alert notification retry completed: {}", result);
        }
    }
}
