package com.crypto.api.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * CORS跨域配置
 * 允许前端应用访问后端API
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Configuration
public class CorsConfig {

    private static final String DEFAULT_ALLOWED_ORIGINS =
            "http://localhost:5173,http://localhost:3000,http://localhost:80,http://localhost:38000";
    private static final Set<String> PRODUCTION_PROFILES = Set.of("prod", "production");

    private final Environment environment;

    @Autowired
    public CorsConfig(Environment environment) {
        this.environment = environment;
    }

    CorsConfig() {
        this.environment = null;
    }

    /**
     * 配置CORS过滤器
     *
     * <p>
     * 按环境变量白名单允许前端来源，并允许所有 API 方法和请求头。
     *
     * @return CorsFilter实例
     */
    @Bean
    public CorsFilter corsFilter() {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        CorsConfiguration config = new CorsConfiguration();

        // 允许凭证
        config.setAllowCredentials(true);

        // [L-A2] 优先通过 Spring Environment 读取 CORS_ALLOWED_ORIGINS（兼容 application.yml /
        // @TestPropertySource / SPI 注入），回落到环境变量；纯 System.getenv 在单测里无法注入。
        String rawAllowedOrigins = null;
        if (environment != null) {
            rawAllowedOrigins = environment.getProperty("CORS_ALLOWED_ORIGINS");
        }
        if (rawAllowedOrigins == null || rawAllowedOrigins.isBlank()) {
            rawAllowedOrigins = System.getenv("CORS_ALLOWED_ORIGINS");
        }
        List<String> allowedOrigins = resolveAllowedOrigins(rawAllowedOrigins);
        validateAllowedOrigins(allowedOrigins, isProductionProfileActive());
        for (String origin : allowedOrigins) {
            config.addAllowedOriginPattern(origin);
        }
        // 允许所有请求头
        config.addAllowedHeader("*");

        // 允许所有HTTP方法
        config.addAllowedMethod("*");

        // 暴露的响应头
        config.addExposedHeader("Authorization");
        config.addExposedHeader("Content-Disposition");

        // 预检请求的有效期(秒)
        config.setMaxAge(3600L);

        // 对所有路径应用CORS配置
        source.registerCorsConfiguration("/**", config);

        log.info("CORS过滤器配置完成（允许来源: {}）", allowedOrigins);
        return new CorsFilter(source);
    }

    List<String> resolveAllowedOrigins(String configuredOrigins) {
        String raw = configuredOrigins == null || configuredOrigins.isBlank()
                ? DEFAULT_ALLOWED_ORIGINS
                : configuredOrigins;
        List<String> origins = Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isBlank())
                .distinct()
                .toList();
        return origins.isEmpty() ? List.of(DEFAULT_ALLOWED_ORIGINS.split(",")) : origins;
    }

    void validateAllowedOrigins(List<String> allowedOrigins, boolean productionProfile) {
        List<String> unsafeOrigins = allowedOrigins.stream()
                .filter(origin -> isUnsafeProductionOrigin(origin, productionProfile))
                .toList();
        if (unsafeOrigins.isEmpty()) {
            return;
        }
        if (productionProfile) {
            throw new IllegalStateException(
                    "Unsafe CORS origins are not allowed in production profiles: " + unsafeOrigins);
        }
        if (unsafeOrigins.contains("*")) {
            log.warn("API CORS allows wildcard origin. Configure CORS_ALLOWED_ORIGINS for production.");
        }
    }

    boolean isProductionProfileActive() {
        if (environment == null) {
            return false;
        }
        return Arrays.stream(environment.getActiveProfiles())
                .map(profile -> profile.toLowerCase(Locale.ROOT))
                .anyMatch(PRODUCTION_PROFILES::contains);
    }

    private boolean isUnsafeProductionOrigin(String origin, boolean productionProfile) {
        if (origin == null || origin.isBlank()) {
            return false;
        }
        String normalized = origin.trim().toLowerCase(Locale.ROOT);
        if ("*".equals(normalized)) {
            return true;
        }
        return productionProfile
                && (normalized.contains("localhost")
                || normalized.contains("127.0.0.1")
                || normalized.contains("example.com"));
    }
}
