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
 * JWT令牌生成与验证工具类
 * <p>
 * 提供JWT令牌的生成、解析、验证等功能，用于用户认证和授权。
 * 使用HS256算法签名，支持自定义过期时间。
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
@Component
public class JwtTokenProvider {

    @Value("${security.jwt.secret:crypto-analysis-platform-secret-key-2026}")
    private String secretKey;

    @Value("${security.jwt.expiration:86400000}")
    private long expirationMs;

    /**
     * 生成JWT令牌
     * <p>
     * 为指定用户名生成JWT令牌，默认角色为USER。
     *
     * @param username 用户名，不能为空
     * @return JWT令牌字符串
     * @throws IllegalArgumentException 如果用户名为空
     */
    public String generateToken(String username) {
        return generateToken(username, null);
    }

    /**
     * 生成JWT令牌（带角色）
     * <p>
     * 为指定用户名和角色生成JWT令牌，角色信息会包含在令牌的claims中。
     *
     * @param username 用户名，不能为空
     * @param role     用户角色，可以为null
     * @return JWT令牌字符串
     * @throws IllegalArgumentException 如果用户名为空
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
     * 从JWT令牌中提取用户名
     * <p>
     * 解析JWT令牌的subject字段，获取用户名。
     *
     * @param token JWT令牌字符串
     * @return 用户名，如果令牌无效则返回null
     */
    public String getUsernameFromToken(String token) {
        try {
            Claims claims = parseToken(token);
            return claims.getSubject();
        } catch (JwtException e) {
            log.error("从令牌中获取用户名失败：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 从JWT令牌中提取用户角色
     * <p>
     * 解析JWT令牌的claims，获取role字段。如果未设置角色，默认返回"USER"。
     *
     * @param token JWT令牌字符串
     * @return 用户角色，如果令牌无效则返回null
     */
    public String getRoleFromToken(String token) {
        try {
            Claims claims = parseToken(token);
            Object role = claims.get("role");
            return role != null ? role.toString() : "USER";
        } catch (JwtException e) {
            log.error("从令牌中获取角色失败：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 验证JWT令牌是否有效
     * <p>
     * 检查令牌的签名、格式和过期时间，判断令牌是否有效。
     *
     * @param token JWT令牌字符串
     * @return true表示令牌有效，false表示无效
     */
    public boolean validateToken(String token) {
        try {
            parseToken(token);
            return true;
        } catch (JwtException e) {
            log.error("JWT令牌验证失败：{}", e.getMessage());
            return false;
        } catch (IllegalArgumentException e) {
            log.error("JWT声明字符串为空：{}", e.getMessage());
            return false;
        }
    }

    /**
     * 解析JWT令牌
     * <p>
     * 使用密钥解析JWT令牌，验证签名并提取claims信息。
     *
     * @param token JWT令牌字符串
     * @return Claims对象，包含令牌的所有声明信息
     * @throws JwtException 如果令牌无效、过期或签名错误
     * @throws IllegalArgumentException 如果令牌为空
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
            log.debug("令牌解析失败：{}", e.getMessage());
            throw new JwtException("Invalid token", e);
        }
    }

    /**
     * 检查JWT令牌是否已过期
     * <p>
     * 解析令牌的过期时间，与当前时间比较判断是否过期。
     *
     * @param token JWT令牌字符串
     * @return true表示已过期，false表示未过期。如果令牌无效，返回true
     */
    public boolean isTokenExpired(String token) {
        try {
            Claims claims = parseToken(token);
            return claims.getExpiration().before(new Date());
        } catch (JwtException e) {
            log.error("检查令牌过期时间失败：{}", e.getMessage());
            return true;
        }
    }

    /**
     * 从Bearer令牌字符串中提取JWT令牌
     * <p>
     * 移除"Bearer "前缀，提取实际的JWT令牌。如果字符串不以"Bearer "开头，直接返回原字符串。
     *
     * @param bearerToken Bearer令牌字符串，格式：Bearer {token}
     * @return JWT令牌字符串
     */
    public static String extractTokenFromBearer(String bearerToken) {
        if (bearerToken != null && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return bearerToken;
    }
}
