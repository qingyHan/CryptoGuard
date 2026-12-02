package com.crypto.api.config;

import com.crypto.api.cognition.routing.CognitionPrincipalScope;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.api.entity.User;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.security.AuthContext;
import com.crypto.api.security.RoleCodes;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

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
public final class InternalApiAuthInterceptor implements HandlerInterceptor {

    private static final Pattern REQUEST_ID_PATTERN =
            Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:-]{7,63}$");
    private static final Pattern SCOPE_PATTERN =
            Pattern.compile("^agent\\.(chat|sessions)$");

    private final List<byte[]> acceptedTokenBytes;
    private final boolean isTokenConfigured;
    private final ObjectMapper objectMapper;
    private final List<String> principalSecrets;
    private static final String RESTORE_BUDGET = InternalApiAuthInterceptor.class.getName() + ".budget";

    @Value("${cognition.py.timeout-ms:60000}")
    private long callbackTimeoutMs = 60_000L;

    private final ObjectProvider<UserMapper> userMapperProvider;
    private final ObjectProvider<RoleMapper> roleMapperProvider;

    @Autowired
    public InternalApiAuthInterceptor(
            @Value("${cognition.internal-api-token:}") String expectedToken,
            @Value("${cognition.internal-api-rotation-token:}") String rotationToken,
            ObjectMapper objectMapper,
            Environment environment,
            @Value("${cognition.py.principal-signing-secret:}") String principalSecret,
            @Value("${cognition.py.principal-signing-secret-rotation:}") String principalRotationSecret,
            ObjectProvider<UserMapper> userMapperProvider,
            ObjectProvider<RoleMapper> roleMapperProvider) {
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
        List<String> secrets = new ArrayList<>(2);
        if (principalSecret != null && !principalSecret.isBlank()) secrets.add(principalSecret.trim());
        if (principalRotationSecret != null && !principalRotationSecret.isBlank()) secrets.add(principalRotationSecret.trim());
        this.principalSecrets = List.copyOf(secrets);
        this.userMapperProvider = userMapperProvider;
        this.roleMapperProvider = roleMapperProvider;
        if (!isTokenConfigured) {
            log.warn("内部 API token 未配置（cognition.internal-api-token 为空）；"
                    + "/api/internal/** 将全部拒绝（fail-closed）。请配置内部 token 后再启用 Python Sidecar 回调。");
        }
    }

    InternalApiAuthInterceptor(
            String expectedToken,
            String rotationToken,
            ObjectMapper objectMapper) {
        this(expectedToken, rotationToken, objectMapper, null, "", "", null, null);
    }

    InternalApiAuthInterceptor(
            String expectedToken,
            String rotationToken,
            ObjectMapper objectMapper,
            Environment environment) {
        this(expectedToken, rotationToken, objectMapper, environment, "", "", null, null);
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
        String path = request.getRequestURI();
        AccessScope accessScope = accessScope(path);
        if (accessScope == null) {
            // 新增内部端点必须先声明数据范围，避免 token-only 访问策略悄然扩散。
            return reject(response, "internal_endpoint_not_classified");
        }
        var deadlines = request.getHeaders(CognitionRequestBudget.HEADER);
        String deadline = deadlines != null && deadlines.hasMoreElements() ? deadlines.nextElement() : null;
        if (deadlines != null && deadlines.hasMoreElements()) {
            return reject(response, HttpServletResponse.SC_BAD_REQUEST, CognitionRequestBudget.INVALID_DEADLINE_CODE);
        }
        CognitionRequestBudget callbackBudget;
        var localLimit = CognitionRequestBudget.configuredTimeout(callbackTimeoutMs);
        try {
            callbackBudget = deadline == null ? CognitionRequestBudget.start(localLimit)
                    : CognitionRequestBudget.received(deadline, localLimit);
        } catch (CognitionRequestBudget.Expired expired) {
            return reject(response, HttpServletResponse.SC_GATEWAY_TIMEOUT, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE);
        } catch (IllegalArgumentException invalid) {
            return reject(response, HttpServletResponse.SC_BAD_REQUEST, CognitionRequestBudget.INVALID_DEADLINE_CODE);
        }
        String encoded = request.getHeader("X-Cognition-Principal");
        boolean principalProvided = encoded != null && !encoded.isBlank();
        if (accessScope == AccessScope.USER || principalProvided) {
            if (principalSecrets.isEmpty()) {
                return reject(response, "principal_signing_not_configured");
            }
            Map<String, Object> principal = verifyPrincipal(encoded);
            if (principal == null) {
                // 内部 token 只证明 sidecar 身份，不能替代最终用户授权。
                return reject(response, accessScope == AccessScope.USER
                        ? "principal_context_required"
                        : "principal_context_invalid");
            }
            // 内部数据与工具回调仅允许对话上下文使用，会话管理 scope 不授予内部数据访问权。
            if (!CognitionPrincipalScope.CHAT.wireValue().equals(principal.get("scope"))) {
                return reject(response, "principal_scope_invalid");
            }
            try {
                if (!callbackBudget.run(() -> setSecurityContext(principal))) {
                    return reject(response, "principal_user_not_found");
                }
            } catch (CognitionRequestBudget.Expired expired) {
                return reject(response, HttpServletResponse.SC_GATEWAY_TIMEOUT, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE);
            }
            request.setAttribute("cognitionPrincipal", principal);
        }
        try {
            request.setAttribute(RESTORE_BUDGET, callbackBudget.bind());
        } catch (CognitionRequestBudget.Expired expired) {
            return reject(response, HttpServletResponse.SC_GATEWAY_TIMEOUT, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE);
        }
        return true;
    }

    @Override
    public void afterCompletion(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                @NonNull Object handler, Exception failure) {
        if (request.getAttribute(RESTORE_BUDGET) instanceof Runnable restore) {
            request.removeAttribute(RESTORE_BUDGET);
            restore.run();
        }
    }

    private enum AccessScope {
        /** 与最终用户租户/权限相关，必须携带签名 principal。 */
        USER,
        /** 只读的服务级市场/运行时事实，不绑定单一用户。 */
        SERVICE
    }

    /**
     * 内部端点的显式数据范围策略。
     * <p>服务级端点仍必须同时满足 token 与网络边界；该列表不是对外授权。</p>
     */
    private AccessScope accessScope(String path) {
        if (path == null) {
            return null;
        }
        if (path.matches(".*/api/internal/alerts$")
                || path.matches(".*/api/internal/alert/[^/]+$")
                || path.matches(".*/api/internal/cases/recall$")) {
            return AccessScope.USER;
        }
        if (path.matches(".*/api/internal/(ops/runtime|kline|arbitrage|onchain|orderbook|suspect|dq/diagnose|symbol-mappings)$")
                || path.matches(".*/api/internal/model/(prediction|outcome/hit-rate)$")
                || path.matches(".*/api/internal/feature/snapshot$")
                || path.matches(".*/api/internal/funding-rate$")) {
            return AccessScope.SERVICE;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> verifyPrincipal(String encoded) {
        if (principalSecrets.isEmpty() || encoded == null || encoded.isBlank()) return null;
        try {
            String[] parts = encoded.split("\\.");
            if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) return null;
            byte[] payloadBytes = Base64.getUrlDecoder().decode(parts[0]);
            byte[] signature = Base64.getUrlDecoder().decode(parts[1]);
            Map<String, Object> payload = objectMapper.readValue(payloadBytes, Map.class);
            Set<String> expected = Set.of("expiresAt", "issuedAt", "principalType", "requestId", "scope",
                    "tenantId", "userId");
            if (!new HashSet<>(payload.keySet()).equals(expected)) return null;
            String canonical = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes);
            if (!canonical.equals(parts[0])) return null;
            boolean valid = false;
            for (String secret : principalSecrets) {
                var mac = javax.crypto.Mac.getInstance("HmacSHA256");
                mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                valid |= MessageDigest.isEqual(mac.doFinal(parts[0].getBytes(StandardCharsets.US_ASCII)), signature);
            }
            if (!valid || !"USER".equals(payload.get("principalType"))
                    || !(payload.get("requestId") instanceof String requestId)
                    || !REQUEST_ID_PATTERN.matcher(requestId).matches()
                    || !(payload.get("scope") instanceof String scope)
                    || !SCOPE_PATTERN.matcher(scope).matches()
                    || !isPositiveId(payload.get("userId")) || !isPositiveId(payload.get("tenantId"))
                    || !(payload.get("issuedAt") instanceof Number)
                    || !(payload.get("expiresAt") instanceof Number)) return null;
            long issued = ((Number) payload.get("issuedAt")).longValue();
            long expires = ((Number) payload.get("expiresAt")).longValue();
            if (expires <= issued || expires - issued > 120 || issued > Instant.now().getEpochSecond() + 30
                    || expires <= Instant.now().getEpochSecond()) return null;
            return payload;
        } catch (java.security.GeneralSecurityException | java.io.IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isPositiveId(Object value) {
        return (value instanceof Integer || value instanceof Long) && ((Number) value).longValue() > 0;
    }

    private boolean setSecurityContext(Map<String, Object> principal) {
        Long userId = ((Number) principal.get("userId")).longValue();
        Long tenantId = ((Number) principal.get("tenantId")).longValue();
        UserMapper userMapper = userMapperProvider == null ? null : userMapperProvider.getIfAvailable();
        User user = userMapper == null ? null : userMapper.selectById(userId);
        if (user == null || user.getStatus() == null || user.getStatus() != 1
                || !tenantId.equals(user.getTenantId())) {
            return false;
        }
        RoleMapper roleMapper = roleMapperProvider == null ? null : roleMapperProvider.getIfAvailable();
        CognitionRequestBudget.requireCurrentTime();
        List<String> roles = roleMapper == null ? List.of("ROLE_USER") : roleMapper.selectRolesByUserId(userId).stream()
                .map(role -> RoleCodes.normalize(role.getRoleCode()))
                .distinct()
                .toList();
        var context = AuthContext.builder().userId(userId)
                .tenantId(tenantId).username(user.getUsername()).roles(roles).build();
        var authentication = new UsernamePasswordAuthenticationToken(
                context.getUsername(), null, roles.stream()
                        .map(SimpleGrantedAuthority::new).toList());
        authentication.setDetails(context);
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return true;
    }

    private boolean reject(HttpServletResponse response, String error) throws Exception {
        return reject(response, HttpServletResponse.SC_UNAUTHORIZED, error);
    }

    private boolean reject(HttpServletResponse response, int status, String error) throws Exception {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(objectMapper.writeValueAsString(Map.of("error", error)));
        return false;
    }
}
