package com.crypto.cognition.llm.impl;

import com.crypto.cognition.config.CognitionProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CompletableFuture;

/**
 * Token 预算控制器。
 * <p>
 * 基于 Redis INCRBY 实现的滑动窗口计量，维护日级和月级两层预算。
 * 当 Token 消耗超过预算阈值时触发告警或强制降级。
 * </p>
 *
 * <h3>Key 设计：</h3>
 * <ul>
 *   <li>日级: {@code cognition:budget:daily:yyyy-MM-dd}，TTL 48h</li>
 *   <li>月级: {@code cognition:budget:monthly:yyyy-MM}，TTL 35d</li>
 * </ul>
 */
@Slf4j
@Component
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class BudgetController {

    private static final String DAILY_KEY_PREFIX = "cognition:budget:daily:";
    private static final String MONTHLY_KEY_PREFIX = "cognition:budget:monthly:";
    private static final DateTimeFormatter DAILY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter MONTHLY_FMT = DateTimeFormatter.ofPattern("yyyy-MM");

    private final StringRedisTemplate redisTemplate;
    private final CognitionProperties properties;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    /** 日级 Token 预算（默认 500 万） */
    private long dailyBudget = 5_000_000L;

    /** 月级 Token 预算（默认 1.5 亿） */
    private long monthlyBudget = 150_000_000L;

    /** 告警阈值百分比（默认 80%） */
    private int alertThresholdPct = 80;

    @Deprecated(since = "3.0.0")
    public BudgetController(StringRedisTemplate redisTemplate) {
        this(redisTemplate, null);
    }

    @Autowired
    @Deprecated(since = "3.0.0")
    public BudgetController(StringRedisTemplate redisTemplate, @Autowired(required = false) CognitionProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        if (properties != null && properties.getLlm() != null && properties.getLlm().getBudget() != null) {
            var budget = properties.getLlm().getBudget();
            this.dailyBudget = budget.getDailyTokens();
            this.monthlyBudget = budget.getMonthlyTokens();
            this.alertThresholdPct = budget.getAlertThresholdPct();
        }
    }

    /**
     * 设置预算配置。
     */
    @Deprecated(since = "3.0.0")
    public void configure(long dailyBudget, long monthlyBudget, int alertThresholdPct) {
        this.dailyBudget = dailyBudget;
        this.monthlyBudget = monthlyBudget;
        this.alertThresholdPct = alertThresholdPct;
    }

    /**
     * 记录一次 Token 消耗。
     *
     * @param tokens 消耗的 Token 数（input + output 合计）
     */
    @Deprecated(since = "3.0.0")
    public void recordUsage(int tokens) {
        if (tokens <= 0) {
            return;
        }

        try {
            String dailyKey = DAILY_KEY_PREFIX + LocalDate.now().format(DAILY_FMT);
            String monthlyKey = MONTHLY_KEY_PREFIX + YearMonth.now().format(MONTHLY_FMT);

            Long dailyTotal = redisTemplate.opsForValue().increment(dailyKey, tokens);
            Long monthlyTotal = redisTemplate.opsForValue().increment(monthlyKey, tokens);

            // 设置 TTL（仅在首次创建时设置）
            if (dailyTotal != null && dailyTotal == tokens) {
                redisTemplate.expire(dailyKey, Duration.ofHours(48));
            }
            if (monthlyTotal != null && monthlyTotal == tokens) {
                redisTemplate.expire(monthlyKey, Duration.ofDays(35));
            }

            String today = LocalDate.now().format(DAILY_FMT);
            String thisMonth = YearMonth.now().format(MONTHLY_FMT);

            // 告警检查与 Slack 通知
            if (dailyTotal != null && dailyTotal >= dailyBudget * alertThresholdPct / 100) {
                log.warn("日级 Token 预算告警：已使用 {}/{} ({}%)",
                        dailyTotal, dailyBudget, dailyTotal * 100 / dailyBudget);
                String dailyAlert80Key = "cognition:budget:daily:alert:80:" + today;
                Boolean isFirst = redisTemplate.opsForValue().setIfAbsent(dailyAlert80Key, "1", Duration.ofHours(48));
                if (Boolean.TRUE.equals(isFirst)) {
                    sendSlackNotification(String.format("⚠️ 日度 Token 消耗已达到 %d%% 警戒线！当前已使用 %d/%d (%.1f%%)",
                            alertThresholdPct, dailyTotal, dailyBudget, (double) dailyTotal * 100 / dailyBudget), "WARN");
                }
            }
            if (dailyTotal != null && dailyTotal >= dailyBudget) {
                String dailyAlert100Key = "cognition:budget:daily:alert:100:" + today;
                Boolean isFirst = redisTemplate.opsForValue().setIfAbsent(dailyAlert100Key, "1", Duration.ofHours(48));
                if (Boolean.TRUE.equals(isFirst)) {
                    sendSlackNotification(String.format("🚨 紧急：日度 Token 消耗已达到 100%% 上限！当前已使用 %d/%d。系统已强制启用 Tertiary 本地模板降级！",
                            dailyTotal, dailyBudget), "CRITICAL");
                }
            }

            if (monthlyTotal != null && monthlyTotal >= monthlyBudget * alertThresholdPct / 100) {
                log.warn("月级 Token 预算告警：已使用 {}/{} ({}%)",
                        monthlyTotal, monthlyBudget, monthlyTotal * 100 / monthlyBudget);
                String monthlyAlert80Key = "cognition:budget:monthly:alert:80:" + thisMonth;
                Boolean isFirst = redisTemplate.opsForValue().setIfAbsent(monthlyAlert80Key, "1", Duration.ofDays(35));
                if (Boolean.TRUE.equals(isFirst)) {
                    sendSlackNotification(String.format("⚠️ 月度 Token 消耗已达到 %d%% 警戒线！当前已使用 %d/%d (%.1f%%)",
                            alertThresholdPct, monthlyTotal, monthlyBudget, (double) monthlyTotal * 100 / monthlyBudget), "WARN");
                }
            }
            if (monthlyTotal != null && monthlyTotal >= monthlyBudget) {
                String monthlyAlert100Key = "cognition:budget:monthly:alert:100:" + thisMonth;
                Boolean isFirst = redisTemplate.opsForValue().setIfAbsent(monthlyAlert100Key, "1", Duration.ofDays(35));
                if (Boolean.TRUE.equals(isFirst)) {
                    sendSlackNotification(String.format("🚨 紧急：月度 Token 消耗已达到 100%% 上限！当前已使用 %d/%d。系统已强制启用 Tertiary 本地模板降级！",
                            monthlyTotal, monthlyBudget), "CRITICAL");
                }
            }
        } catch (Exception e) {
            log.warn("记录 Token 消耗发生 Redis 底层异常，静默容错保障主交易正常走完", e);
        }
    }

    private void sendSlackNotification(String text, String level) {
        String webhookUrl = null;
        if (properties != null && properties.getLlm() != null && properties.getLlm().getBudget() != null) {
            webhookUrl = properties.getLlm().getBudget().getSlackWebhookUrl();
        }

        if (webhookUrl == null || webhookUrl.isBlank()) {
            log.info("未配置 Slack Webhook URL，跳过告警发送。告警内容: [{}]", text);
            return;
        }

        String color = "WARN".equals(level) ? "#FFCC00" : "#FF0000";
        String title = "WARN".equals(level) ? "LLM 预算使用警告 (80% 水位)" : "LLM 预算超限熔断 (100% 上限)";

        // 构造简美高颜值 Slack JSON 消息体
        String jsonPayload = String.format(
                "{" +
                "  \"text\": \"🚨 [Crypto Cognition] LLM 预算警报\"," +
                "  \"attachments\": [" +
                "    {" +
                "      \"color\": \"%s\"," +
                "      \"title\": \"%s\"," +
                "      \"text\": \"%s\"," +
                "      \"fields\": [" +
                "        {" +
                "          \"title\": \"触发时间\"," +
                "          \"value\": \"%s\"," +
                "          \"short\": true" +
                "        }," +
                "        {" +
                "          \"title\": \"报警级别\"," +
                "          \"value\": \"%s\"," +
                "          \"short\": true" +
                "        }" +
                "      ]," +
                "      \"ts\": %d" +
                "    }" +
                "  ]" +
                "}",
                color,
                title,
                text.replace("\"", "\\\""),
                LocalDate.now().format(DAILY_FMT),
                level,
                System.currentTimeMillis() / 1000
        );

        String finalWebhookUrl = webhookUrl;
        CompletableFuture.runAsync(() -> {
            try {
                HttpRequest httpRequest = HttpRequest.newBuilder()
                        .uri(URI.create(finalWebhookUrl))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                        .build();

                HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    log.info("Slack 预算告警发送成功: [{}]", level);
                } else {
                    log.warn("Slack 预算告警发送失败, 响应状态码: {}, 响应体: {}", response.statusCode(), response.body());
                }
            } catch (Exception e) {
                log.warn("发送 Slack 预算告警异常: {}", e.getMessage());
            }
        });
    }

    /**
     * 检查是否已超出日级或月级预算。
     *
     * @return true 表示预算已超限，应强制降级到模板
     */
    @Deprecated(since = "3.0.0")
    public boolean isOverBudget() {
        long dailyUsage = getCurrentDailyUsage();
        long monthlyUsage = getCurrentMonthlyUsage();
        return dailyUsage >= dailyBudget || monthlyUsage >= monthlyBudget;
    }

    /**
     * 获取当前日级 Token 使用量。
     */
    @Deprecated(since = "3.0.0")
    public long getCurrentDailyUsage() {
        try {
            String dailyKey = DAILY_KEY_PREFIX + LocalDate.now().format(DAILY_FMT);
            String value = redisTemplate.opsForValue().get(dailyKey);
            return value != null ? Long.parseLong(value) : 0L;
        } catch (Exception e) {
            log.warn("查询当前日级 Token 使用量失败，返回 0 以防止死锁", e);
            return 0L;
        }
    }

    /**
     * 获取当前月级 Token 使用量。
     */
    @Deprecated(since = "3.0.0")
    public long getCurrentMonthlyUsage() {
        try {
            String monthlyKey = MONTHLY_KEY_PREFIX + YearMonth.now().format(MONTHLY_FMT);
            String value = redisTemplate.opsForValue().get(monthlyKey);
            return value != null ? Long.parseLong(value) : 0L;
        } catch (Exception e) {
            log.warn("查询当前月级 Token 使用量失败，返回 0 以防止死锁", e);
            return 0L;
        }
    }

    /**
     * 获取预算使用状态摘要。
     *
     * @return 格式化的状态字符串
     */
    @Deprecated(since = "3.0.0")
    public String getBudgetStatus() {
        long daily = getCurrentDailyUsage();
        long monthly = getCurrentMonthlyUsage();
        return String.format("日级: %d/%d (%.1f%%) | 月级: %d/%d (%.1f%%)",
                daily, dailyBudget, (double) daily * 100 / dailyBudget,
                monthly, monthlyBudget, (double) monthly * 100 / monthlyBudget);
    }
}
