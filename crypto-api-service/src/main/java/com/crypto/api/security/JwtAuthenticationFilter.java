package com.crypto.api.security;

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

    public JwtAuthenticationFilter(JwtTokenProvider jwtTokenProvider,
                                   JwtRevocationService revocationService) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.revocationService = revocationService;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain) throws ServletException, IOException {

        String token = extractBearerToken(request);
        if (token != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            authenticate(token);
        }

        filterChain.doFilter(request, response);
    }

    private void authenticate(String token) {
        try {
            Claims claims = jwtTokenProvider.parseClaims(token);
            if (!JwtTokenProvider.TOKEN_TYPE_ACCESS.equals(
                    claims.get(JwtTokenProvider.CLAIM_TOKEN_TYPE, String.class))
                    || revocationService.isRevoked(claims.getId())) {
                return;
            }

            String username = claims.getSubject();
            List<String> roles = getRoles(claims);
            var authorities = roles.stream()
                    .map(SimpleGrantedAuthority::new)
                    .toList();
            AuthContext authContext = AuthContext.builder()
                    .userId(getLongClaim(claims, JwtTokenProvider.CLAIM_USER_ID))
                    .tenantId(getLongClaim(claims, JwtTokenProvider.CLAIM_TENANT_ID))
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
