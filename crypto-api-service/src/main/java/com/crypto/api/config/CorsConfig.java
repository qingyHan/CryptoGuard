package com.crypto.api.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.Arrays;
import java.util.List;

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

        // 允许的来源（从环境变量读取，默认允许本地开发端口）
        // 生产环境应设置 CORS_ALLOWED_ORIGINS=https://your-domain.com
        List<String> allowedOrigins = resolveAllowedOrigins(System.getenv("CORS_ALLOWED_ORIGINS"));
        for (String origin : allowedOrigins) {
            config.addAllowedOriginPattern(origin);
        }
        if (allowedOrigins.contains("*")) {
            log.warn("API CORS allows wildcard origin. Configure CORS_ALLOWED_ORIGINS for production.");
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
}
