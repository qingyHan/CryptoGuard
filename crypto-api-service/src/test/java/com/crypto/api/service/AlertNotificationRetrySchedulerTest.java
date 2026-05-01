package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AlertNotificationRetrySchedulerTest {

    @Test
    void retryShouldSkipWhenDisabled() {
        NotificationProperties properties = new NotificationProperties();
        AlertNotificationRoutingService routingService = mock(AlertNotificationRoutingService.class);
        AlertNotificationRetryScheduler scheduler = new AlertNotificationRetryScheduler(properties, routingService);

        scheduler.retryFailedExternalDeliveries();

        verify(routingService, never()).retryFailedDeliveries(isNull(), isNull(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void retryShouldScanFailedDeliveriesWhenEnabled() {
        NotificationProperties properties = new NotificationProperties();
        properties.setRetryEnabled(true);
        properties.setRetryBatchLimit(7);
        AlertNotificationRoutingService routingService = mock(AlertNotificationRoutingService.class);
        when(routingService.retryFailedDeliveries(null, null, 7)).thenReturn(Map.of("scanned", 0));
        AlertNotificationRetryScheduler scheduler = new AlertNotificationRetryScheduler(properties, routingService);

        scheduler.retryFailedExternalDeliveries();

        verify(routingService).retryFailedDeliveries(null, null, 7);
    }
}
