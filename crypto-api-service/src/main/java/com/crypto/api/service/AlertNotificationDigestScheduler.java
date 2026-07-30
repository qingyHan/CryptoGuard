package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 告警邮件摘要的定时触发层，分布式执行策略由统一调度协调器负责。
 */
@Service
public class AlertNotificationDigestScheduler {

    static final String JOB_NAME = "alert-notification-digest";

    private final NotificationProperties properties;
    private final AlertNotificationDigestService digestService;
    private final ScheduledJobCoordinator scheduledJobCoordinator;

    public AlertNotificationDigestScheduler(
            NotificationProperties properties,
            AlertNotificationDigestService digestService,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this.properties = properties;
        this.digestService = digestService;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
    }

    @Scheduled(cron = "${crypto.notification.digest.cron:0 5 0 * * *}", zone = "UTC")
    public void deliverPreviousDayDigest() {
        if (!properties.getDigest().isEnabled()) {
            return;
        }
        scheduledJobCoordinator.run(JOB_NAME, digestService::deliverPreviousDayDigest);
    }
}
