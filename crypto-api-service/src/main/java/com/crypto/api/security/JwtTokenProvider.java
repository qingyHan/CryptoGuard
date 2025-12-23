package com.crypto.api.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * JWT 令牌生成与验证工具类
 * 用于用户认证的令牌处理
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
@Component
public class JwtTokenProvider {

    @Value("${security.jwt.secret:crypto-analysis-platform-secret-key-2025}")
    private String secretKey;

    @Value("${security.jwt.expiration:86400000}")
    private long expirationMs;

    /**
     * 生成JWT令牌
     *
     * @param username 用户名
     * @return JWT令牌
     */
    public String generateToken(String username) {
        return generateToken(username, null);
    }

    /**
     * 生成JWT令牌(带角色)
     *
     * @param username 用户名
     * @param role     用户角色
     * @return JWT令牌
     */
    @SuppressWarnings("deprecation")
    public String generateToken(String username, String role) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("Username cannot be null or empty");
        }

        long nowMillis = System.currentTimeMillis();
        Date now = new Date(nowMillis);
        Date expiresAt = new Date(nowMillis + expirationMs);

        var builder = Jwts.builder()
                .setSubject(username)
                .setIssuedAt(now)
                .setExpiration(expiresAt)
                .signWith(SignatureAlgorithm.HS256, secretKey.getBytes(StandardCharsets.UTF_8));

        if (role != null && !role.isEmpty()) {
            builder.claim("role", role);
        }

        return builder.compact();
    }

    /**
     * 获取令牌中的用户名
     *
     * @param token JWT令牌
     * @return 用户名
     */
    public String getUsernameFromToken(String token) {
        try {
            Claims claims = parseToken(token);
            return claims.getSubject();
        } catch (JwtException e) {
            log.error("Failed to get username from token: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 获取令牌中的角色
     *
     * @param token JWT令牌
     * @return 角色
     */
    public String getRoleFromToken(String token) {
        try {
            Claims claims = parseToken(token);
            Object role = claims.get("role");
            return role != null ? role.toString() : "USER";
        } catch (JwtException e) {
            log.error("Failed to get role from token: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 验证JWT令牌
     *
     * @param token JWT令牌
     * @return 是否有效
     */
    public boolean validateToken(String token) {
        try {
            parseToken(token);
            return true;
        } catch (JwtException e) {
            log.error("JWT validation failed: {}", e.getMessage());
            return false;
        } catch (IllegalArgumentException e) {
            log.error("JWT claims string is empty: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 解析JWT令牌
     *
     * @param token JWT令牌
     * @return Claims对象
     */
    @SuppressWarnings("deprecation")
    private Claims parseToken(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("Token cannot be null or empty");
        }

        try {
            return (Claims) Jwts.parser()
                    .setSigningKey(secretKey.getBytes(StandardCharsets.UTF_8))
                    .build()
                    .parseClaimsJws(token)
                    .getBody();
        } catch (Exception e) {
            log.debug("Token parsing failed: {}", e.getMessage());
            throw new JwtException("Invalid token", e);
        }
    }

    /**
     * 检查令牌是否过期
     *
     * @param token JWT令牌
     * @return 是否过期
     */
    public boolean isTokenExpired(String token) {
        try {
            Claims claims = parseToken(token);
            return claims.getExpiration().before(new Date());
        } catch (JwtException e) {
            log.error("Failed to check token expiration: {}", e.getMessage());
            return true;
        }
    }

    /**
     * 从Bearer令牌中提取JWT令牌
     *
     * @param bearerToken Bearer令牌
     * @return JWT令牌
     */
    public static String extractTokenFromBearer(String bearerToken) {
        if (bearerToken != null && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return bearerToken;
    }
}
