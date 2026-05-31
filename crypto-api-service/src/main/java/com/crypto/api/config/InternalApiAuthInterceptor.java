package com.crypto.api.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * 内部 API（{@code /api/internal/**}）统一鉴权拦截器。
 * <p>
 * [3.1.0 安全加固 C4] 此前每个内部端点手写 {@code if(!authorized(req)) return unauthorized()}，
 * 新增端点极易遗漏；且 token 比较使用 {@code String.equals} 非常量时间，存在计时侧信道。
 * 本拦截器集中处理 {@code X-Internal-Token} 校验：
 * </p>
 * <ul>
 *   <li>统一覆盖 {@code /api/internal/**}，新增端点自动受保护，杜绝漏写；</li>
 *   <li>使用 {@link MessageDigest#isEqual} 常量时间比较，消除计时侧信道；</li>
 *   <li>未配置 token 时默认拒绝（fail-closed），移除"允许免鉴权"逃生开关。</li>
 * </ul>
 * <p>
 * 注意：{@code /api/internal/**} 在 SecurityConfig 中 permitAll，鉴权完全由本拦截器负责
 * （Python Sidecar 用 X-Internal-Token 而非 JWT 回调，不能走 JWT 授权链）。
 * 生产环境仍应通过 nginx / k8s NetworkPolicy 限制只允许内部容器访问。
 * </p>
 *
 * @since 3.1.0
 */
@Slf4j
@Component
public class InternalApiAuthInterceptor implements HandlerInterceptor {

    private final byte[] expectedTokenBytes;
    private final boolean tokenConfigured;
    private final ObjectMapper objectMapper;

    public InternalApiAuthInterceptor(
            @Value("${cognition.py.internal-token:}") String expectedToken,
            ObjectMapper objectMapper) {
        String token = expectedToken == null ? "" : expectedToken.trim();
        this.tokenConfigured = !token.isEmpty();
        this.expectedTokenBytes = token.getBytes(StandardCharsets.UTF_8);
        this.objectMapper = objectMapper;
        if (!tokenConfigured) {
            log.warn("内部 API token 未配置（cognition.py.internal-token 为空）；"
                    + "/api/internal/** 将全部拒绝（fail-closed）。请配置内部 token 后再启用 Python Sidecar 回调。");
        }
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request,
                             @NonNull HttpServletResponse response,
                             @NonNull Object handler) throws Exception {
        if (!tokenConfigured) {
            return reject(response, "internal_token_not_configured");
        }
        String got = request.getHeader("X-Internal-Token");
        if (got == null) {
            return reject(response, "internal_token_missing");
        }
        boolean ok = MessageDigest.isEqual(expectedTokenBytes, got.getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            return reject(response, "internal_token_invalid");
        }
        return true;
    }

    private boolean reject(HttpServletResponse response, String error) throws Exception {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(objectMapper.writeValueAsString(Map.of("error", error)));
        return false;
    }
}
