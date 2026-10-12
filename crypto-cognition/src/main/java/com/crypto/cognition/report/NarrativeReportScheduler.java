package com.crypto.cognition.report;

import com.crypto.cognition.port.outbound.ScheduledTaskCoordinator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

/**
 * 叙事报告定时任务调度器。
 * <p>
 * 每日 09:00 自动生成日报，每周一 09:00 自动生成周报，
 * 并拉取 MySQL 订阅配置，将生成的 Markdown 报告分发至用户邮箱。
 * 内置 {@code JavaMailSender} 软防线，在缺失邮件服务凭证时优雅降级为日志模拟。
 * </p>
 */
@Slf4j
@Component
@SuppressWarnings("deprecation") // Scheduler remains attached to legacy Java report fallback until Python review fully owns it.
public class NarrativeReportScheduler {

    static final String DAILY_TASK_NAME = "cognition-narrative-daily";
    static final String WEEKLY_TASK_NAME = "cognition-narrative-weekly";

    private final NarrativeReportService reportService;
    private final JdbcTemplate mysqlJdbcTemplate;
    private final JavaMailSender mailSender;
    private final ScheduledTaskCoordinator scheduledTaskCoordinator;

    @Autowired
    public NarrativeReportScheduler(
            NarrativeReportService reportService,
            JdbcTemplate mysqlJdbcTemplate,
            @Autowired(required = false) JavaMailSender mailSender,
            ScheduledTaskCoordinator scheduledTaskCoordinator) {
        this.reportService = reportService;
        this.mysqlJdbcTemplate = mysqlJdbcTemplate;
        this.mailSender = mailSender;
        this.scheduledTaskCoordinator = scheduledTaskCoordinator;
    }

    /**
     * 每日上午 09:00 执行日报生成与推送。
     */
    @Scheduled(cron = "0 0 9 * * ?")
    public void generateDailyReport() {
        scheduledTaskCoordinator.run(DAILY_TASK_NAME, this::generateDailyReportInternal);
    }

    private void generateDailyReportInternal() {
        log.info("定时任务触发：开始生成每日叙事报告");
        try {
            NarrativeReportResult report = reportService.generateReport("DAILY");
            sendReportToSubscribers(report);
            log.info("每日叙事报告定时任务执行完毕");
        } catch (Exception e) {
            log.error("生成每日叙事报告定时任务失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 每周一上午 09:00 执行周报生成与推送。
     */
    @Scheduled(cron = "0 0 9 * * MON")
    public void generateWeeklyReport() {
        scheduledTaskCoordinator.run(WEEKLY_TASK_NAME, this::generateWeeklyReportInternal);
    }

    private void generateWeeklyReportInternal() {
        log.info("定时任务触发：开始生成每周叙事报告");
        try {
            NarrativeReportResult report = reportService.generateReport("WEEKLY");
            sendReportToSubscribers(report);
            log.info("每周叙事报告定时任务执行完毕");
        } catch (Exception e) {
            log.error("生成每周叙事报告定时任务失败: {}", e.getMessage(), e);
        }
    }

    private void sendReportToSubscribers(NarrativeReportResult report) {
        List<String> emails = fetchSubscribers(report.getReportType());
        log.info("报告类型: {}, 订阅用户邮箱数: {}", report.getReportType(), emails.size());

        int recipientIndex = 0;
        for (String email : emails) {
            if (email == null || email.trim().isEmpty()) {
                continue;
            }
            recipientIndex++;
            if (mailSender != null) {
                try {
                    SimpleMailMessage message = new SimpleMailMessage();
                    message.setTo(email);
                    message.setSubject(report.getTitle() + " - " + report.getReportId());
                    message.setText(report.getContent());
                    message.setFrom("no-reply@crypto-cognition.com");
                    mailSender.send(message);
                    log.info("邮件报告发送成功: reportType={}, recipientIndex={}",
                            report.getReportType(), recipientIndex);
                } catch (Exception e) {
                    log.error("邮件报告发送失败: reportType={}, recipientIndex={}, errorType={}",
                            report.getReportType(), recipientIndex, e.getClass().getSimpleName());
                }
            } else {
                log.info("[邮件发送模拟] 邮件服务未装配: reportType={}, recipientIndex={}",
                        report.getReportType(), recipientIndex);
            }
        }
    }

    private List<String> fetchSubscribers(String reportType) {
        String sql = "SELECT email FROM user_report_subscriptions WHERE report_type = ? AND enabled = true";
        try {
            return mysqlJdbcTemplate.query(sql, (rs, rowNum) -> rs.getString("email"), reportType);
        } catch (Exception e) {
            log.error("从 MySQL 查询订阅用户列表失败: {}", e.getMessage(), e);
            return Collections.emptyList();
        }
    }
}
