package com.crypto.api.config;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 安全配置属性
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Data
@Slf4j
@Configuration
@ConfigurationProperties(prefix = "security-config")
public class SecurityConfigProperties {

    private JwtConfig jwt = new JwtConfig();

    @PostConstruct
    public void validate() {
        if (jwt.getSecret() == null || jwt.getSecret().isBlank()) {
            throw new IllegalStateException(
                    "JWT secret must be configured via environment variable JWT_SECRET or property security-config.jwt.secret. "
                    + "Generate one with: openssl rand -base64 48");
        }
        if (jwt.getSecret().length() < 32) {
            throw new IllegalStateException(
                    "JWT secret must be at least 32 characters. Generate one with: openssl rand -base64 48");
        }
    }

    /**
     * JWT配置
     */
    @Data
    public static class JwtConfig {
        /**
         * JWT签名密钥，必须通过环境变量 JWT_SECRET 或配置文件注入。
         * 生产环境请使用至少256位的随机密钥。
         * 示例: openssl rand -base64 48
         */
        private String secret;
        private long expiration = 86400000L;  // 24小时(毫秒)
        private long refreshExpiration = 604800000L; // 7天(毫秒)
    }
}
