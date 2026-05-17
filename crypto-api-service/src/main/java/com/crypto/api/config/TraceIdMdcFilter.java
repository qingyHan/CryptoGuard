package com.crypto.api.config;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.UUID;

/**
 * [M-X2] 每个请求注入 traceId 到 MDC，配合 logback-spring.xml 在日志中输出。
 * 优先使用前端 / 网关传入的 X-Trace-Id；缺失则生成 16 位 hex。
 * 同时把 traceId 回写到响应头，便于前端排障关联。
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@Component
public class TraceIdMdcFilter implements Filter {

    public static final String MDC_KEY = "traceId";
    public static final String HEADER_KEY = "X-Trace-Id";

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String existing = null;
        if (request instanceof HttpServletRequest http) {
            existing = http.getHeader(HEADER_KEY);
        }
        String traceId = (existing != null && !existing.isBlank())
                ? existing
                : UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        MDC.put(MDC_KEY, traceId);
        try {
            if (response instanceof HttpServletResponse http) {
                http.setHeader(HEADER_KEY, traceId);
            }
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }
}
