package com.crypto.api.config;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 告警外送渠道配置。
 *
 * <p>Webhook 与邮件通过外部提供方 HTTP 端点发送；Telegram 使用 Bot API 的
 * token 与 chat id，不复用通用 Bearer 鉴权语义。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "crypto.notification")
@SuppressFBWarnings(
        value = {"EI_EXPOSE_REP", "EI_EXPOSE_REP2"},
        justification = "Spring Boot 需要共享可变嵌套配置对象完成 ConfigurationProperties 绑定")
public class NotificationProperties {

    private ExternalChannel webhook = new ExternalChannel();
    private ExternalChannel email = new ExternalChannel();
    private TelegramChannel telegram = new TelegramChannel();
    private boolean retryEnabled = true;
    private long retryIntervalMs = 300000;
    private int retryBatchLimit = 50;
    /** C-09：一条投递最多尝试的次数，用尽后进入死信（DEAD_LETTER），不再重试。 */
    private int maxAttempts = 8;
    /** 外送认领的有效期；过期可以接管，完成写回仍必须匹配认领身份。 */
    private long claimLeaseMs = 30000;
    /** C-09：已结束的投递（送达、已读、跳过、死信）保留的天数。 */
    private int retentionDays = 30;
    /** C-09：输入事件回执保留的天数（长于 Kafka 重放窗口）。 */
    private int receiptRetentionDays = 14;
    private Digest digest = new Digest();

    public ExternalChannel channel(String name) {
        if ("EMAIL".equalsIgnoreCase(name)) {
            return email;
        }
        if ("WEBHOOK".equalsIgnoreCase(name)) {
            return webhook;
        }
        if ("TELEGRAM".equalsIgnoreCase(name)) {
            return telegram;
        }
        return null;
    }

    @Data
    public static class ExternalChannel {
        private boolean enabled = false;
        private String url = "";
        private String secret = "";
        private long timeoutMs = 3000;
    }

    @Data
    @EqualsAndHashCode(callSuper = true)
    public static class TelegramChannel extends ExternalChannel {
        private String apiBaseUrl = "https://api.telegram.org";
        private String botToken = "";
        private String chatId = "";
    }

    @Data
    public static class Digest {
        private boolean enabled = false;
        private String cron = "0 5 0 * * *";
        private int candidateLimit = 5000;
        private int retryLimit = 50;
        private int topSymbolLimit = 5;
    }
}
