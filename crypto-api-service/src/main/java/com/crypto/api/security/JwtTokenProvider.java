package com.crypto.api.security;

import com.crypto.api.dto.auth.AuthUserProfile;
import com.crypto.common.utils.DateTimeUtil;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * JWT 令牌提供者
 */
@Component
public class JwtTokenProvider {

    public static final String CLAIM_TOKEN_TYPE = "type";
    public static final String CLAIM_USER_ID = "userId";
    public static final String CLAIM_TENANT_ID = "tenantId";
    public static final String CLAIM_ROLES = "roles";
    public static final String TOKEN_TYPE_ACCESS = "access";
    public static final String TOKEN_TYPE_REFRESH = "refresh";

    private final SecurityConfigProperties properties;

    public JwtTokenProvider(SecurityConfigProperties properties) {
        this.properties = properties;
    }

    public String createAccessToken(AuthUserProfile user) {
        Date now = new Date();
        long expiration = properties.getJwt().getExpiration();
        Date expiry = new Date(now.getTime() + expiration);

        // 为每个 token 生成 jti（uuid），配合 JwtRevocationService 支持主动吊销
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(user.getUsername())
                .issuedAt(now)
                .expiration(expiry)
                .claim(CLAIM_TOKEN_TYPE, TOKEN_TYPE_ACCESS)
                .claim(CLAIM_USER_ID, user.getUserId())
                .claim(CLAIM_TENANT_ID, user.getTenantId())
                .claim(CLAIM_ROLES, user.getRoles())
                .signWith(getSigningKey())
                .compact();
    }

    public String createRefreshToken(AuthUserProfile user) {
        Date now = new Date();
        long refreshExpiration = properties.getJwt().getRefreshExpiration();
        Date expiry = new Date(now.getTime() + refreshExpiration);

        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(user.getUsername())
                .issuedAt(now)
                .expiration(expiry)
                .claim(CLAIM_TOKEN_TYPE, TOKEN_TYPE_REFRESH)
                .claim(CLAIM_USER_ID, user.getUserId())
                .claim(CLAIM_TENANT_ID, user.getTenantId())
                .claim(CLAIM_ROLES, user.getRoles())
                .signWith(getSigningKey())
                .compact();
    }

    /** 获取 jti（JWT 唯一 id），用于黑名单查询；老 token（无 jti）返回 null。 */
    public String getJti(String token) {
        return parseClaims(token).getId();
    }

    public boolean validateToken(String token) {
        try {
            parseClaims(token);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    public Claims parseClaims(String token) {
        try {
            return parseClaims(token, getSigningKey());
        } catch (JwtException | IllegalArgumentException activeFailure) {
            SecretKey rotationKey = getRotationVerificationKey();
            if (rotationKey == null) {
                throw activeFailure;
            }
            return parseClaims(token, rotationKey);
        }
    }

    private Claims parseClaims(String token, SecretKey key) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public String getUsername(String token) {
        return parseClaims(token).getSubject();
    }

    public List<String> getRoles(String token) {
        Object roles = parseClaims(token).get(CLAIM_ROLES);
        if (roles instanceof List<?>) {
            return ((List<?>) roles).stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    public String getTokenType(String token) {
        return parseClaims(token).get(CLAIM_TOKEN_TYPE, String.class);
    }

    public Long getUserId(String token) {
        Object value = parseClaims(token).get(CLAIM_USER_ID);
        return value == null ? null : Long.parseLong(String.valueOf(value));
    }

    public Long getTenantId(String token) {
        Object value = parseClaims(token).get(CLAIM_TENANT_ID);
        return value == null ? null : Long.parseLong(String.valueOf(value));
    }

    public LocalDateTime getExpiration(String token) {
        Date expiration = parseClaims(token).getExpiration();
        return LocalDateTime.ofInstant(expiration.toInstant(), DateTimeUtil.UTC_ZONE);
    }

    public long getAccessTokenTtlSeconds() {
        return properties.getJwt().getExpiration() / 1000L;
    }

    public long getRefreshTokenTtlSeconds() {
        return properties.getJwt().getRefreshExpiration() / 1000L;
    }

    private SecretKey getSigningKey() {
        return keyFrom(properties.getJwt().getSecret());
    }

    private SecretKey getRotationVerificationKey() {
        String secret = properties.getJwt().getRotationSecret();
        return secret == null || secret.isBlank() ? null : keyFrom(secret);
    }

    private SecretKey keyFrom(String secret) {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }
}
