package com.crypto.api.security;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

import static com.crypto.api.security.ProductionTokenPolicy.findKnownWeakPattern;
import static com.crypto.api.security.ProductionTokenPolicy.isProduction;
import static com.crypto.api.security.ProductionTokenPolicy.validateProductionToken;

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

    @Autowired
    private Environment environment;

    @PostConstruct
    public void validate() {
        String secret = jwt.getSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "JWT secret must be configured via environment variable JWT_SECRET or property security-config.jwt.secret. "
                    + "Generate one with a cryptographically secure base64url generator");
        }
        if (secret.length() < 32) {
            throw new IllegalStateException("JWT secret must be at least 32 characters");
        }
        boolean isProductionProfile = isProduction(environment);
        validateWeakPattern("JWT secret", secret, isProductionProfile);
        if (isProductionProfile) {
            validateProductionToken("JWT_SECRET", secret);
        }

        String rotationSecret = jwt.getRotationSecret();
        if (rotationSecret != null && !rotationSecret.isBlank()) {
            if (rotationSecret.length() < 32) {
                throw new IllegalStateException("JWT rotation secret must be at least 32 characters");
            }
            if (MessageDigest.isEqual(
                    secret.getBytes(StandardCharsets.UTF_8),
                    rotationSecret.getBytes(StandardCharsets.UTF_8))) {
                throw new IllegalStateException("JWT rotation secret must differ from the active secret");
            }
            validateWeakPattern("JWT rotation secret", rotationSecret, isProductionProfile);
            if (isProductionProfile) {
                validateProductionToken("JWT_SECRET_ROTATION", rotationSecret);
            }
        }
        log.info("[SECURITY] JWT secret loaded ({} chars, rotation overlap configured={}). Active profiles: {}",
                secret.length(),
                rotationSecret != null && !rotationSecret.isBlank(),
                environment == null ? "n/a" : Arrays.toString(environment.getActiveProfiles()));
    }

    private void validateWeakPattern(String name, String value, boolean isProductionProfile) {
        String pattern = findKnownWeakPattern(value);
        if (pattern == null) {
            return;
        }
        String message = name + " contains a well-known development pattern '" + pattern + "'";
        if (isProductionProfile) {
            throw new IllegalStateException(message);
        }
        log.warn("[SECURITY] {} (allowed in non-prod profile)", message);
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
        /** 仅在受控三阶段轮换期间用于兼容校验的临时密钥。 */
        private String rotationSecret;
        private long expiration = 86400000L;  // 24小时(毫秒)
        private long refreshExpiration = 604800000L; // 7天(毫秒)
    }
}
