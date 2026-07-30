package com.crypto.api.security;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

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

    private static final List<String> KNOWN_WEAK_SECRET_PATTERNS = Arrays.asList(
            "admin123456",
            "changeme",
            "replace_with",
            "local-dev",
            "local_dev",
            "local-placeholder",
            "default",
            "test-secret",
            "test_secret",
            "example"
    );
    private static final Set<String> PRODUCTION_PROFILES = Set.of("prod", "production");

    private JwtConfig jwt = new JwtConfig();

    @Autowired
    private Environment environment;

    @PostConstruct
    public void validate() {
        String secret = jwt.getSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "JWT secret must be configured via environment variable JWT_SECRET or property security-config.jwt.secret. "
                    + "Generate one with: openssl rand -base64 48");
        }
        if (secret.length() < 32) {
            throw new IllegalStateException(
                    "JWT secret must be at least 32 characters. Generate one with: openssl rand -base64 48");
        }
        boolean isProdProfile = environment != null
                && Arrays.stream(environment.getActiveProfiles()).anyMatch(PRODUCTION_PROFILES::contains);
        String lowered = secret.toLowerCase();
        for (String pattern : KNOWN_WEAK_SECRET_PATTERNS) {
            if (lowered.contains(pattern)) {
                String msg = "JWT secret appears to contain a well-known development pattern '"
                        + pattern + "'. Rotate immediately. Generate one with: openssl rand -base64 48";
                if (isProdProfile) {
                    throw new IllegalStateException(msg);
                }
                log.warn("[SECURITY] {} (allowed in non-prod profile)", msg);
                break;
            }
        }
        log.info("[SECURITY] JWT secret loaded ({} chars). Active profiles: {}",
                secret.length(),
                environment == null ? "n/a" : Arrays.toString(environment.getActiveProfiles()));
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
