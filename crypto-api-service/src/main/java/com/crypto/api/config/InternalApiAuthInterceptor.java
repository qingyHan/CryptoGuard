package com.crypto.api.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.crypto.api.security.ProductionTokenPolicy.isProduction;
import static com.crypto.api.security.ProductionTokenPolicy.validateProductionToken;

/**
 * 内部 API（{@code /api/internal/**}）统一鉴权拦截器。
 * <p>
 * 此前每个内部端点手写 {@code if(!authorized(req)) return unauthorized()}，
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
 */
@Slf4j
@Component
public class InternalApiAuthInterceptor implements HandlerInterceptor {

    private final List<byte[]> acceptedTokenBytes;
    private final boolean isTokenConfigured;
    private final ObjectMapper objectMapper;

    @Autowired
    public InternalApiAuthInterceptor(
            @Value("${cognition.internal-api-token:}") String expectedToken,
            @Value("${cognition.internal-api-rotation-token:}") String rotationToken,
            ObjectMapper objectMapper,
            Environment environment) {
        String active = expectedToken == null ? "" : expectedToken.trim();
        String rotation = rotationToken == null ? "" : rotationToken.trim();
        validateTokenContract(active, rotation, environment);

        List<byte[]> accepted = new ArrayList<>(2);
        if (!active.isEmpty()) {
            accepted.add(active.getBytes(StandardCharsets.UTF_8));
        }
        if (!rotation.isEmpty()) {
            accepted.add(rotation.getBytes(StandardCharsets.UTF_8));
        }
        this.acceptedTokenBytes = List.copyOf(accepted);
        this.isTokenConfigured = !acceptedTokenBytes.isEmpty();
        this.objectMapper = objectMapper;
        if (!isTokenConfigured) {
            log.warn("内部 API token 未配置（cognition.internal-api-token 为空）；"
                    + "/api/internal/** 将全部拒绝（fail-closed）。请配置内部 token 后再启用 Python Sidecar 回调。");
        }
    }

    InternalApiAuthInterceptor(
            String expectedToken,
            String rotationToken,
            ObjectMapper objectMapper) {
        this(expectedToken, rotationToken, objectMapper, null);
    }

    private static void validateTokenContract(
            String active,
            String rotation,
            Environment environment) {
        if (!rotation.isEmpty() && active.isEmpty()) {
            throw new IllegalStateException(
                    "Java internal API rotation token requires an active token");
        }
        if (!rotation.isEmpty() && MessageDigest.isEqual(
                active.getBytes(StandardCharsets.UTF_8),
                rotation.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalStateException(
                    "Java internal API active and rotation tokens must differ");
        }

        boolean isProductionProfile = isProduction(environment);
        if (!isProductionProfile) {
            return;
        }
        if (active.isEmpty()) {
            throw new IllegalStateException(
                    "JAVA_API_INTERNAL_TOKEN must be configured in production");
        }
        validateProductionToken("JAVA_API_INTERNAL_TOKEN", active);
        if (!rotation.isEmpty()) {
            validateProductionToken("JAVA_API_INTERNAL_TOKEN_ROTATION", rotation);
        }
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request,
                             @NonNull HttpServletResponse response,
                             @NonNull Object handler) throws Exception {
        if (!isTokenConfigured) {
            return reject(response, "internal_token_not_configured");
        }
        String got = request.getHeader("X-Internal-Token");
        if (got == null) {
            return reject(response, "internal_token_missing");
        }
        byte[] received = got.getBytes(StandardCharsets.UTF_8);
        boolean isAccepted = false;
        for (byte[] accepted : acceptedTokenBytes) {
            isAccepted |= MessageDigest.isEqual(accepted, received);
        }
        if (!isAccepted) {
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
