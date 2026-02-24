package com.crypto.api.config;

import com.crypto.api.entity.ApiAuditLog;
import com.crypto.api.repository.ApiAuditLogMapper;
import com.crypto.api.security.CurrentUserContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * API 审计日志拦截器
 */
@Slf4j
@Component
public class ApiAuditLogInterceptor implements HandlerInterceptor {

    private static final String ATTR_START = "audit_start_time";

    private final ApiAuditLogMapper apiAuditLogMapper;

    public ApiAuditLogInterceptor(ApiAuditLogMapper apiAuditLogMapper) {
        this.apiAuditLogMapper = apiAuditLogMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        request.setAttribute(ATTR_START, System.currentTimeMillis());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
            Object handler, Exception ex) {
        String uri = request.getRequestURI();
        if (skip(uri)) {
            return;
        }
        try {
            Long start = (Long) request.getAttribute(ATTR_START);
            long duration = start == null ? 0L : System.currentTimeMillis() - start;
            String requestId = request.getHeader("X-Request-Id");
            if (requestId == null || requestId.isBlank()) {
                requestId = UUID.randomUUID().toString().replace("-", "");
            }

            ApiAuditLog logRecord = ApiAuditLog.builder()
                    .tenantId(CurrentUserContext.tenantIdOrDefault())
                    .userId(CurrentUserContext.userIdOrNull())
                    .endpoint(uri)
                    .method(request.getMethod())
                    .requestId(requestId)
                    .clientIp(resolveClientIp(request))
                    .statusCode(response.getStatus())
                    .durationMs(duration)
                    .createdAt(LocalDateTime.now())
                    .build();
            apiAuditLogMapper.insert(logRecord);
        } catch (Exception e) {
            log.debug("audit log insert failed: {}", e.getMessage());
        }
    }

    private boolean skip(String uri) {
        return uri == null
                || uri.startsWith("/actuator")
                || uri.startsWith("/swagger-ui")
                || uri.startsWith("/v3/api-docs")
                || uri.startsWith("/error")
                || uri.startsWith("/favicon");
    }

    private String resolveClientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        String real = request.getHeader("X-Real-IP");
        if (real != null && !real.isBlank()) {
            return real;
        }
        return request.getRemoteAddr();
    }
}

