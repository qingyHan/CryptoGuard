package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AlertNotificationRetrySchedulerTest {

    @Test
    void retryShouldSkipWhenDisabled() {
        NotificationProperties properties = new NotificationProperties();
        properties.setRetryEnabled(false);
        AlertNotificationRoutingService routingService = mock(AlertNotificationRoutingService.class);
        ScheduledJobCoordinator coordinator = mock(ScheduledJobCoordinator.class);
        AlertNotificationRetryScheduler scheduler = new AlertNotificationRetryScheduler(
                properties, routingService, coordinator);

        scheduler.retryFailedDeliveries();

        verify(routingService, never()).retryFailedDeliveries(isNull(), isNull(), org.mockito.ArgumentMatchers.anyInt());
        verify(coordinator, never()).run(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void retryShouldScanFailedDeliveriesWhenEnabled() {
        NotificationProperties properties = new NotificationProperties();
        properties.setRetryEnabled(true);
        properties.setRetryBatchLimit(7);
        AlertNotificationRoutingService routingService = mock(AlertNotificationRoutingService.class);
        when(routingService.retryFailedDeliveries(null, null, 7)).thenReturn(Map.of("scanned", 0));
        ScheduledJobCoordinator coordinator = mock(ScheduledJobCoordinator.class);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return true;
        }).when(coordinator).run(
                org.mockito.ArgumentMatchers.eq(AlertNotificationRetryScheduler.JOB_NAME),
                org.mockito.ArgumentMatchers.any());
        AlertNotificationRetryScheduler scheduler = new AlertNotificationRetryScheduler(
                properties, routingService, coordinator);

        scheduler.retryFailedDeliveries();

        verify(routingService).retryFailedDeliveries(null, null, 7);
        verify(coordinator).run(
                org.mockito.ArgumentMatchers.eq(AlertNotificationRetryScheduler.JOB_NAME),
                org.mockito.ArgumentMatchers.any());
    }
}
