package com.crypto.api.security;

import io.jsonwebtoken.Claims;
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
        // [M-A6] 校验签名 + 类型后再查 jti 黑名单；命中即拒绝认证
        if (token != null && jwtTokenProvider.validateToken(token)
                && JwtTokenProvider.TOKEN_TYPE_ACCESS.equals(jwtTokenProvider.getTokenType(token))
                && !revocationService.isRevoked(jwtTokenProvider.getJti(token))
                && SecurityContextHolder.getContext().getAuthentication() == null) {

            Claims claims = jwtTokenProvider.parseClaims(token);
            String username = claims.getSubject();
            List<String> roles = jwtTokenProvider.getRoles(token);
            Long userId = jwtTokenProvider.getUserId(token);
            Long tenantId = jwtTokenProvider.getTenantId(token);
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
        }

        filterChain.doFilter(request, response);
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
