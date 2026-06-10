package com.crypto.api.config;

import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.util.pattern.PathPatternParser;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Single source for legacy API routes that are in a controlled deprecation window.
 */
@Component
public class DeprecatedApiRegistry {

    private static final ZonedDateTime DEFAULT_SUNSET_AT =
            ZonedDateTime.of(2026, 9, 5, 0, 0, 0, 0, ZoneOffset.UTC);
    private static final PathPatternParser PATH_PATTERN_PARSER = new PathPatternParser();

    private final List<DeprecatedApiEndpoint> endpoints;

    /**
     * 生产构造：当前**没有任何弃用端点**。
     * <p>
     * 项目已彻底去除接口版本号前缀（v1/v2），早期的单数 {@code /api/backtest/*} 便捷端点也已直接删除，
     * 因此弃用清单为空。本类与配套的 {@link DeprecatedApiInterceptor} / OpenAPI customizer 作为
     * <b>可复用的优雅下线基建</b>保留：将来需要平滑退役任意端点时，只需在此登记一条
     * {@link DeprecatedApiEndpoint}，框架便会自动注入符合规范的 {@code Deprecation} / {@code Sunset}
     * (RFC 8594) / {@code Link: rel="successor-version"} (RFC 8288) 响应头并在 OpenAPI 标记 deprecated。
     * </p>
     */
    public DeprecatedApiRegistry() {
        this(List.of());
    }

    /** 可注入构造：供测试用自定义清单独立验证下线机制（与生产清单是否为空解耦）。 */
    public DeprecatedApiRegistry(List<DeprecatedApiEndpoint> endpoints) {
        this.endpoints = List.copyOf(endpoints);
    }

    public List<DeprecatedApiEndpoint> endpoints() {
        return endpoints;
    }

    public Optional<DeprecatedApiEndpoint> find(HttpMethod method, String requestPath) {
        if (method == null || requestPath == null || requestPath.isBlank()) {
            return Optional.empty();
        }
        return endpoints.stream()
                .filter(endpoint -> endpoint.method().equals(method))
                .filter(endpoint -> matches(endpoint.legacyPath(), requestPath))
                .findFirst();
    }

    private boolean matches(String legacyPath, String requestPath) {
        if (legacyPath.equals(requestPath)) {
            return true;
        }
        return PATH_PATTERN_PARSER.parse(legacyPath).matches(PathContainer.parsePath(requestPath));
    }
}
