package com.crypto.api.security;

import com.crypto.api.dto.auth.AuthUserProfile;
import com.crypto.common.utils.DateTimeUtil;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JwtTokenProviderExtendedTest {

    private static final String TEST_SECRET = "unit-test-secret-key-0123456789012345678901234567";
    private JwtTokenProvider provider;
    private AuthUserProfile testUser;

    @BeforeEach
    void setUp() {
        SecurityConfigProperties properties = new SecurityConfigProperties();
        properties.getJwt().setSecret(TEST_SECRET);
        properties.getJwt().setExpiration(3600_000L);      // 1 hour
        properties.getJwt().setRefreshExpiration(7200_000L); // 2 hours

        provider = new JwtTokenProvider(properties);

        testUser = AuthUserProfile.builder()
                .userId(42L)
                .tenantId(5L)
                .username("testuser")
                .roles(List.of("ROLE_USER", "ROLE_ADMIN"))
                .build();
    }

    @Test
    void validateToken_expiredToken_returnsFalse() {
        // Create a token that expired 1 second ago
        SecretKey key = Keys.hmacShaKeyFor(TEST_SECRET.getBytes(StandardCharsets.UTF_8));
        String expired = Jwts.builder()
                .subject("expired-user")
                .issuedAt(new Date(System.currentTimeMillis() - 10_000))
                .expiration(new Date(System.currentTimeMillis() - 1_000))
                .signWith(key)
                .compact();

        assertFalse(provider.validateToken(expired));
    }

    @Test
    void validateToken_tamperedToken_returnsFalse() {
        String token = provider.createAccessToken(testUser);
        // Tamper with the token by changing a character
        String tampered = token.substring(0, token.length() - 5) + "XXXXX";

        assertFalse(provider.validateToken(tampered));
    }

    @Test
    void validateToken_rotationOverlap_acceptsBothWhileSigningWithActiveSecret() {
        String rotationSecret = "rotation-secret-key-012345678901234567890123456";
        SecurityConfigProperties overlapProps = new SecurityConfigProperties();
        overlapProps.getJwt().setSecret(TEST_SECRET);
        overlapProps.getJwt().setRotationSecret(rotationSecret);
        overlapProps.getJwt().setExpiration(3600_000L);
        JwtTokenProvider overlapProvider = new JwtTokenProvider(overlapProps);

        SecretKey rotationKey = Keys.hmacShaKeyFor(rotationSecret.getBytes(StandardCharsets.UTF_8));
        String rotationSigned = Jwts.builder()
                .subject("rotation-user")
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(rotationKey)
                .compact();

        assertTrue(overlapProvider.validateToken(rotationSigned));
        assertTrue(overlapProvider.validateToken(overlapProvider.createAccessToken(testUser)));

        SecurityConfigProperties rotationOnlyProps = new SecurityConfigProperties();
        rotationOnlyProps.getJwt().setSecret(rotationSecret);
        JwtTokenProvider rotationOnlyProvider = new JwtTokenProvider(rotationOnlyProps);
        assertFalse(rotationOnlyProvider.validateToken(overlapProvider.createAccessToken(testUser)));
    }

    @Test
    void validateToken_wrongSecret_returnsFalse() {
        // Create token with different secret
        SecurityConfigProperties otherProps = new SecurityConfigProperties();
        otherProps.getJwt().setSecret("different-secret-key-0123456789012345678901234567");
        otherProps.getJwt().setExpiration(3600_000L);

        JwtTokenProvider otherProvider = new JwtTokenProvider(otherProps);
        String token = otherProvider.createAccessToken(testUser);

        assertFalse(provider.validateToken(token));
    }

    @Test
    void getUserId_returnsCorrectValue() {
        String token = provider.createAccessToken(testUser);
        assertEquals(42L, provider.getUserId(token));
    }

    @Test
    void getTenantId_returnsCorrectValue() {
        String token = provider.createAccessToken(testUser);
        assertEquals(5L, provider.getTenantId(token));
    }

    @Test
    void getTenantId_nullTenant_returnsNull() {
        AuthUserProfile noTenant = AuthUserProfile.builder()
                .userId(1L).username("no-tenant").roles(List.of()).build();
        String token = provider.createAccessToken(noTenant);
        assertNull(provider.getTenantId(token));
    }

    @Test
    void getRoles_returnsAllRoles() {
        String token = provider.createAccessToken(testUser);
        List<String> roles = provider.getRoles(token);

        assertEquals(2, roles.size());
        assertTrue(roles.contains("ROLE_USER"));
        assertTrue(roles.contains("ROLE_ADMIN"));
    }

    @Test
    void getExpiration_returnsValidFutureDateTime() {
        String token = provider.createAccessToken(testUser);
        LocalDateTime expiration = provider.getExpiration(token);
        LocalDateTime expected = LocalDateTime.ofInstant(
                provider.parseClaims(token).getExpiration().toInstant(),
                DateTimeUtil.UTC_ZONE);

        assertNotNull(expiration);
        assertEquals(expected, expiration);
        assertTrue(expiration.isAfter(DateTimeUtil.nowUtc()));
    }

    @Test
    void getAccessTokenTtlSeconds_convertsCorrectly() {
        // Expiration is 3600_000 ms = 3600 seconds
        assertEquals(3600L, provider.getAccessTokenTtlSeconds());
    }

    @Test
    void validateToken_nullToken_returnsFalse() {
        assertFalse(provider.validateToken(null));
    }

    @Test
    void validateToken_emptyString_returnsFalse() {
        assertFalse(provider.validateToken(""));
    }

    @Test
    void validateToken_garbageString_returnsFalse() {
        assertFalse(provider.validateToken("this-is-not-a-jwt"));
    }
}
