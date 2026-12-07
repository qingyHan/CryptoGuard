package com.crypto.api.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Adds deprecation headers for legacy routes that remain callable during migration.
 */
@Component
public final class DeprecatedApiInterceptor implements HandlerInterceptor {

    public static final String ATTR_DEPRECATED_ENDPOINT = "api.deprecated.endpoint";
    public static final String ATTR_DEPRECATED_HIT = "api.deprecated.hit";
    public static final String ATTR_TARGET_PATH = "api.deprecated.targetPath";
    public static final String ATTR_RESOURCE_DOMAIN = "api.resourceDomain";
    public static final String ATTR_API_STATUS = "api.status";

    private final DeprecatedApiRegistry deprecatedApiRegistry;

    public DeprecatedApiInterceptor() {
        this(new DeprecatedApiRegistry());
    }

    @Autowired
    public DeprecatedApiInterceptor(ObjectProvider<DeprecatedApiRegistry> deprecatedApiRegistryProvider) {
        this(deprecatedApiRegistryProvider.getIfAvailable(DeprecatedApiRegistry::new));
    }

    DeprecatedApiInterceptor(DeprecatedApiRegistry deprecatedApiRegistry) {
        this.deprecatedApiRegistry = deprecatedApiRegistry;
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request,
                             @NonNull HttpServletResponse response,
                             @NonNull Object handler) {
        HttpMethod method = HttpMethod.valueOf(request.getMethod());
        deprecatedApiRegistry.find(method, request.getRequestURI())
                .ifPresent(endpoint -> markDeprecated(request, response, endpoint));
        return true;
    }

    private void markDeprecated(HttpServletRequest request,
                                HttpServletResponse response,
                                DeprecatedApiEndpoint endpoint) {
        response.setHeader("Deprecation", "true");
        response.setHeader("Sunset", endpoint.sunsetHeaderValue());
        response.setHeader("Link", endpoint.linkHeaderValue());
        response.setHeader("X-API-Deprecated-Reason", endpoint.reason());
        response.setHeader("X-API-Successor", endpoint.targetPath());

        request.setAttribute(ATTR_DEPRECATED_ENDPOINT, endpoint);
        request.setAttribute(ATTR_DEPRECATED_HIT, true);
        request.setAttribute(ATTR_TARGET_PATH, endpoint.targetPath());
        request.setAttribute(ATTR_RESOURCE_DOMAIN, endpoint.owner());
        request.setAttribute(ATTR_API_STATUS, "deprecated");
    }
}
