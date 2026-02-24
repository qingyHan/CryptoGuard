package com.crypto.api.security;

import com.crypto.api.config.SecurityConfigProperties;
import com.crypto.api.dto.auth.AuthUserProfile;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

class JwtTokenProviderTest {

    @Test
    void shouldCreateAndParseAccessToken() {
        SecurityConfigProperties properties = new SecurityConfigProperties();
        properties.getJwt().setSecret("unit-test-secret-key-0123456789012345678901234567");
        properties.getJwt().setExpiration(3600_000L);

        JwtTokenProvider provider = new JwtTokenProvider(properties);
        AuthUserProfile user = AuthUserProfile.builder()
                .userId(10L)
                .tenantId(2L)
                .username("tester")
                .roles(List.of("ROLE_USER", "ROLE_ADMIN"))
                .build();

        String token = provider.createAccessToken(user);
        Assertions.assertTrue(provider.validateToken(token));
        Assertions.assertEquals("tester", provider.getUsername(token));
        Assertions.assertEquals(JwtTokenProvider.TOKEN_TYPE_ACCESS, provider.getTokenType(token));
        Assertions.assertEquals(10L, provider.getUserId(token));
        Assertions.assertEquals(2L, provider.getTenantId(token));
        Assertions.assertTrue(provider.getRoles(token).contains("ROLE_ADMIN"));
    }

    @Test
    void shouldCreateRefreshTokenWithType() {
        SecurityConfigProperties properties = new SecurityConfigProperties();
        properties.getJwt().setSecret("unit-test-secret-key-0123456789012345678901234567");
        properties.getJwt().setRefreshExpiration(7200_000L);

        JwtTokenProvider provider = new JwtTokenProvider(properties);
        AuthUserProfile user = AuthUserProfile.builder()
                .userId(99L)
                .tenantId(1L)
                .username("refresh-user")
                .roles(List.of("ROLE_USER"))
                .build();

        String token = provider.createRefreshToken(user);
        Assertions.assertTrue(provider.validateToken(token));
        Assertions.assertEquals(JwtTokenProvider.TOKEN_TYPE_REFRESH, provider.getTokenType(token));
    }
}
