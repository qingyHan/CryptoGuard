package com.crypto.api.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * External alert notification channel configuration.
 */
@Data
@Component
@ConfigurationProperties(prefix = "crypto.notification")
public class NotificationProperties {

    private ExternalChannel webhook = new ExternalChannel();
    private ExternalChannel email = new ExternalChannel();
    private ExternalChannel telegram = new ExternalChannel();
    private boolean retryEnabled = false;
    private long retryIntervalMs = 300000;
    private int retryBatchLimit = 50;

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
}
