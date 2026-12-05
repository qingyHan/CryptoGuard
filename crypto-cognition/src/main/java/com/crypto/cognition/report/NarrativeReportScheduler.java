package com.crypto.cognition.report;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.port.outbound.NarrativeReportStore;
import com.crypto.cognition.port.outbound.ScheduledTaskCoordinator;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** 逐订阅者生成、归档并投递；失败保留到协调器，不模拟成功发送。 */
@Component
@Slf4j
public class NarrativeReportScheduler {
    static final String DAILY_TASK_NAME = "cognition-narrative-daily";
    static final String WEEKLY_TASK_NAME = "cognition-narrative-weekly";

    private final NarrativeReportService reports;
    private final NarrativeReportStore store;
    private final JavaMailSender mailSender;
    private final ScheduledTaskCoordinator coordinator;
    private final boolean enabled;
    private final String mailFrom;
    private final Duration runTimeout;

    public NarrativeReportScheduler(NarrativeReportService reports, NarrativeReportStore store,
                                     @Nullable JavaMailSender mailSender,
                                     ScheduledTaskCoordinator coordinator, CognitionProperties properties,
                                     @Value("${cognition.reports.mail-from:${spring.mail.username:}}") String mailFrom,
                                     @Value("${cognition.reports.run-timeout-ms:${cognition.py.timeout-ms:60000}}")
                                     long runTimeoutMs) {
        this.reports = reports;
        this.store = store;
        this.mailSender = mailSender;
        this.coordinator = coordinator;
        this.enabled = properties.isEnabled();
        this.mailFrom = mailFrom == null ? "" : mailFrom.trim();
        this.runTimeout = CognitionRequestBudget.configuredTimeout(runTimeoutMs);
    }

    @Scheduled(cron = "0 0 9 * * ?")
    public void generateDailyReport() {
        coordinator.run(DAILY_TASK_NAME, () -> generate(NarrativeReportType.DAILY));
    }

    @Scheduled(cron = "0 0 9 * * MON")
    public void generateWeeklyReport() {
        coordinator.run(WEEKLY_TASK_NAME, () -> generate(NarrativeReportType.WEEKLY));
    }

    private void generate(NarrativeReportType type) {
        if (!enabled) return;
        var budget = CognitionRequestBudget.start(runTimeout);
        var subscribers = budget.run(() -> store.findSubscribers(type));
        budget.requireTime();
        if (subscribers.isEmpty()) return;
        if (mailSender == null || mailFrom.isBlank()) throw new IllegalStateException("report_mail_unavailable");
        int failures = 0;
        for (var subscriber : subscribers) {
            budget.requireTime();
            try {
                var report = reports.generateReport(type, subscriber.reader(), budget);
                budget.requireTime();
                // 分析包含外部调用；投递前再次确认订阅、地址、账号、租户及角色均未改变。
                if (!budget.run(() -> store.isCurrentSubscriber(subscriber, type))) {
                    throw new IllegalStateException("report_subscriber_changed");
                }
                var message = new SimpleMailMessage();
                message.setTo(subscriber.email());
                message.setFrom(mailFrom);
                message.setSubject(report.getTitle() + " - " + report.getReportId());
                message.setText(report.getContent());
                budget.requireTime();
                mailSender.send(message);
            } catch (CognitionRequestBudget.Expired | NarrativeReportStore.ArchiveOutcomeUnknown stopped) {
                throw stopped;
            } catch (RuntimeException failure) {
                failures++;
                log.warn("订阅报告未完成投递: reportType={}, reason={}", type, failure.getClass().getSimpleName());
            }
        }
        budget.requireTime();
        if (failures > 0) throw new IllegalStateException("report_subscriber_deliveries_failed: " + failures);
    }
}
