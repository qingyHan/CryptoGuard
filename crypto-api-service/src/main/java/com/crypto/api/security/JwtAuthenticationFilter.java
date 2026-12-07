package com.crypto.api.security;

import com.crypto.api.exception.BizCode;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.lang.NonNull;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * JWT 认证过滤器
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtAccessAuthentication accessAuthentication;
    private final RequestAttributeSecurityContextRepository contextRepository =
            new RequestAttributeSecurityContextRepository();

    public JwtAuthenticationFilter(JwtAccessAuthentication accessAuthentication) {
        this.accessAuthentication = accessAuthentication;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain) throws ServletException, IOException {

        String token = extractBearerToken(request);
        if (token != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            try {
                var access = accessAuthentication.authenticate(token);
                if (access != null) {
                    SecurityContextHolder.getContext().setAuthentication(access.authentication());
                }
            } catch (RevocationStoreUnavailableException | DataAccessException unavailable) {
                // 无法确认令牌未被吊销：不放行，也不按匿名继续（那会变成 401、让前端清掉会话）
                writeUnavailable(response);
                return;
            }
            // 仅在当前 HTTP 请求内保留认证，供 SSE 完成和错误派发恢复；不创建 Session。
            if (SecurityContextHolder.getContext().getAuthentication() != null) {
                contextRepository.saveContext(SecurityContextHolder.getContext(), request, response);
            }
        }

        filterChain.doFilter(request, response);
    }

    static void writeUnavailable(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setHeader(HttpHeaders.RETRY_AFTER, "5");
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":" + BizCode.AUTH_BACKEND_UNAVAILABLE.getCode()
                + ",\"message\":\"Authentication backend unavailable\",\"success\":false}");
    }

    private String extractBearerToken(HttpServletRequest request) {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || authHeader.isBlank()) {
            return null;
        }
        if (authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return null;
    }
}
