package com.crypto.api.security;

import com.crypto.api.entity.Role;
import com.crypto.api.entity.User;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.UserMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * JWT 认证过滤器
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenProvider jwtTokenProvider;
    private final JwtRevocationService revocationService;
    private final RequestAttributeSecurityContextRepository contextRepository =
            new RequestAttributeSecurityContextRepository();
    private volatile UserMapper userMapper;
    private volatile RoleMapper roleMapper;

    public JwtAuthenticationFilter(JwtTokenProvider jwtTokenProvider,
                                   JwtRevocationService revocationService) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.revocationService = revocationService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCurrentUserMappers(UserMapper userMapper, RoleMapper roleMapper) {
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain) throws ServletException, IOException {

        String token = extractBearerToken(request);
        if (token != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            try {
                authenticate(token);
            } catch (RevocationStoreUnavailableException unavailable) {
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

    private void authenticate(String token) {
        try {
            Claims claims = jwtTokenProvider.parseClaims(token);
            String jti = claims.getId();
            if (!JwtTokenProvider.TOKEN_TYPE_ACCESS.equals(
                    claims.get(JwtTokenProvider.CLAIM_TOKEN_TYPE, String.class))
                    || jti == null || jti.isBlank()
                    || revocationService.isRevoked(jti)) {
                return;
            }

            String username = claims.getSubject();
            Long userId = getLongClaim(claims, JwtTokenProvider.CLAIM_USER_ID);
            if (username == null || username.isBlank() || userId == null || userId <= 0) {
                return;
            }
            // FR-26：签发早于该用户「登出所有设备」的令牌不再接受
            if (revocationService.isRevokedForUser(userId, claims.getIssuedAt())) {
                return;
            }
            User currentUser = userMapper == null ? null : userMapper.selectById(userId);
            if (userMapper != null && (currentUser == null || !Integer.valueOf(1).equals(currentUser.getStatus()))) {
                return;
            }
            Long tenantId = currentUser != null ? currentUser.getTenantId()
                    : getLongClaim(claims, JwtTokenProvider.CLAIM_TENANT_ID);
            if (tenantId == null || tenantId <= 0) {
                return;
            }
            List<String> roles = currentUser != null && roleMapper != null
                    ? roleMapper.selectRolesByUserId(userId).stream()
                    .map(Role::getRoleCode)
                    .filter(java.util.Objects::nonNull)
                    .map(role -> role.startsWith("ROLE_") ? role : "ROLE_" + role.toUpperCase())
                    .distinct()
                    .toList()
                    : getRoles(claims);
            if (currentUser != null && roles.isEmpty()) {
                roles = List.of("ROLE_USER");
            }
            var authorities = roles.stream()
                    .map(SimpleGrantedAuthority::new)
                    .toList();
            AuthContext authContext = AuthContext.builder()
                    .userId(userId)
                    .tenantId(tenantId)
                    .username(username)
                    .roles(roles)
                    .build();

            UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                    username,
                    null,
                    authorities);
            authentication.setDetails(authContext);
            SecurityContextHolder.getContext().setAuthentication(authentication);
        } catch (JwtException | IllegalArgumentException ignored) {
            // 无效或已过期 token 不建立认证，由后续 Spring Security 授权链统一返回 401。
        }
    }

    static void writeUnavailable(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setHeader(HttpHeaders.RETRY_AFTER, "5");
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":" + com.crypto.api.exception.BizCode.AUTH_BACKEND_UNAVAILABLE.getCode()
                + ",\"message\":\"Authentication backend unavailable\",\"success\":false}");
    }

    private static List<String> getRoles(Claims claims) {
        Object roles = claims.get(JwtTokenProvider.CLAIM_ROLES);
        if (!(roles instanceof List<?> roleList)) {
            return List.of();
        }
        return roleList.stream().map(String::valueOf).toList();
    }

    private static Long getLongClaim(Claims claims, String name) {
        Object value = claims.get(name);
        return value == null ? null : Long.parseLong(String.valueOf(value));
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
