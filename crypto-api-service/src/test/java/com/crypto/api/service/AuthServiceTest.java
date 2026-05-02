package com.crypto.api.service;

import com.crypto.api.dto.auth.AuthTokenResponse;
import com.crypto.api.dto.auth.LoginRequest;
import com.crypto.api.entity.RefreshToken;
import com.crypto.api.entity.Role;
import com.crypto.api.entity.User;
import com.crypto.api.repository.RefreshTokenMapper;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.security.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.crypto.api.repository.UserRoleMapper;
import com.crypto.api.repository.TenantMapper;

class AuthServiceTest {

    private AuthenticationManager authManager;
    private UserMapper userMapper;
    private RoleMapper roleMapper;
    private UserRoleMapper userRoleMapper;
    private TenantMapper tenantMapper;
    private RefreshTokenMapper refreshTokenMapper;
    private JwtTokenProvider jwtTokenProvider;
    private PasswordEncoder passwordEncoder;

    private AuthService authService;

    @BeforeEach
    void setUp() {
        authManager = mock(AuthenticationManager.class);
        userMapper = mock(UserMapper.class);
        roleMapper = mock(RoleMapper.class);
        userRoleMapper = mock(UserRoleMapper.class);
        tenantMapper = mock(TenantMapper.class);
        refreshTokenMapper = mock(RefreshTokenMapper.class);
        jwtTokenProvider = mock(JwtTokenProvider.class);
        passwordEncoder = mock(PasswordEncoder.class);

        authService = new AuthService(authManager, userMapper, roleMapper, userRoleMapper, tenantMapper,
                refreshTokenMapper, jwtTokenProvider, passwordEncoder);
    }

    // =========== login() ===========

    @Test
    void login_nullRequest_throwsBadCredentials() {
        assertThrows(BadCredentialsException.class, () -> authService.login(null));
    }

    @Test
    void login_nullUsername_throwsBadCredentials() {
        LoginRequest req = new LoginRequest();
        req.setPassword("pass");
        assertThrows(BadCredentialsException.class, () -> authService.login(req));
    }

    @Test
    void login_successful_returnsTokens() {
        LoginRequest req = new LoginRequest();
        req.setUsername("admin");
        req.setPassword("pass123");

        Authentication auth = mock(Authentication.class);
        when(authManager.authenticate(any())).thenReturn(auth);

        User user = buildUser(1L, "admin");
        when(userMapper.selectOne(any())).thenReturn(user);

        Role role = new Role();
        role.setRoleCode("ADMIN");
        when(roleMapper.selectRolesByUserId(1L)).thenReturn(List.of(role));

        when(jwtTokenProvider.createAccessToken(any())).thenReturn("access-token");
        when(jwtTokenProvider.createRefreshToken(any())).thenReturn("refresh-token");
        when(jwtTokenProvider.getExpiration(anyString())).thenReturn(LocalDateTime.now().plusDays(7));
        when(jwtTokenProvider.getAccessTokenTtlSeconds()).thenReturn(86400L);
        when(refreshTokenMapper.insert(any())).thenReturn(1);

        AuthTokenResponse response = authService.login(req);

        assertEquals("access-token", response.getAccessToken());
        assertEquals("refresh-token", response.getRefreshToken());
        assertEquals("Bearer", response.getTokenType());
        assertEquals(86400L, response.getExpiresIn());
        assertNotNull(response.getUser());
        assertEquals("admin", response.getUser().getUsername());
        ArgumentCaptor<RefreshToken> tokenCaptor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenMapper).insert(tokenCaptor.capture());
        assertNotEquals("refresh-token", tokenCaptor.getValue().getToken());
        assertEquals(64, tokenCaptor.getValue().getToken().length());
    }

    @Test
    void login_disabledException_throwsBadCredentials() {
        LoginRequest req = new LoginRequest();
        req.setUsername("blocked");
        req.setPassword("pass");

        when(authManager.authenticate(any())).thenThrow(new DisabledException("disabled"));

        BadCredentialsException ex = assertThrows(BadCredentialsException.class,
                () -> authService.login(req));
        assertEquals("User is disabled", ex.getMessage());
    }

    @Test
    void login_authFails_legacyPasswordSucceeds() {
        LoginRequest req = new LoginRequest();
        req.setUsername("legacy");
        req.setPassword("plaintext123");

        when(authManager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));

        // legacy password scenario: user has plaintext password stored
        User user = buildUser(2L, "legacy");
        user.setPasswordHash("plaintext123");
        when(userMapper.selectOne(any())).thenReturn(user);
        when(passwordEncoder.encode("plaintext123")).thenReturn("$2a$10$encoded");
        when(userMapper.updateById(any())).thenReturn(1);

        Role role = new Role();
        role.setRoleCode("USER");
        when(roleMapper.selectRolesByUserId(2L)).thenReturn(List.of(role));

        when(jwtTokenProvider.createAccessToken(any())).thenReturn("at");
        when(jwtTokenProvider.createRefreshToken(any())).thenReturn("rt");
        when(jwtTokenProvider.getExpiration(anyString())).thenReturn(LocalDateTime.now().plusDays(7));
        when(jwtTokenProvider.getAccessTokenTtlSeconds()).thenReturn(3600L);
        when(refreshTokenMapper.insert(any())).thenReturn(1);

        AuthTokenResponse response = authService.login(req);

        assertNotNull(response);
        // verify password was migrated
        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userMapper).updateById(captor.capture());
        assertEquals("$2a$10$encoded", captor.getValue().getPasswordHash());
    }

    @Test
    void login_authFails_legacyAlsoFails_throwsBadCredentials() {
        LoginRequest req = new LoginRequest();
        req.setUsername("unknown");
        req.setPassword("wrong");

        when(authManager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));
        when(userMapper.selectOne(any())).thenReturn(null); // user not found

        assertThrows(BadCredentialsException.class, () -> authService.login(req));
    }

    @Test
    void login_userNotFoundAfterAuth_throwsBadCredentials() {
        LoginRequest req = new LoginRequest();
        req.setUsername("ghost");
        req.setPassword("pass");

        when(authManager.authenticate(any())).thenReturn(mock(Authentication.class));
        when(userMapper.selectOne(any())).thenReturn(null);

        assertThrows(BadCredentialsException.class, () -> authService.login(req));
    }

    // =========== refresh() ===========

    @Test
    void refresh_nullToken_throwsBadCredentials() {
        assertThrows(BadCredentialsException.class, () -> authService.refresh(null));
    }

    @Test
    void refresh_blankToken_throwsBadCredentials() {
        assertThrows(BadCredentialsException.class, () -> authService.refresh("  "));
    }

    @Test
    void refresh_invalidToken_throwsBadCredentials() {
        when(jwtTokenProvider.validateToken("bad-token")).thenReturn(false);
        assertThrows(BadCredentialsException.class, () -> authService.refresh("bad-token"));
    }

    @Test
    void refresh_wrongTokenType_throwsBadCredentials() {
        when(jwtTokenProvider.validateToken("access-token")).thenReturn(true);
        when(jwtTokenProvider.getTokenType("access-token")).thenReturn(JwtTokenProvider.TOKEN_TYPE_ACCESS);

        assertThrows(BadCredentialsException.class, () -> authService.refresh("access-token"));
    }

    @Test
    void refresh_successful_rotatesHashedRefreshToken() {
        String oldToken = "old-refresh-token";
        String newToken = "new-refresh-token";
        when(jwtTokenProvider.validateToken(oldToken)).thenReturn(true);
        when(jwtTokenProvider.getTokenType(oldToken)).thenReturn(JwtTokenProvider.TOKEN_TYPE_REFRESH);
        when(jwtTokenProvider.getUserId(oldToken)).thenReturn(1L);

        RefreshToken dbToken = RefreshToken.builder()
                .id(10L)
                .userId(1L)
                .token("legacy-plaintext")
                .expiresAt(LocalDateTime.now().plusDays(1))
                .revoked(0)
                .build();
        when(refreshTokenMapper.selectOne(any())).thenReturn(dbToken);
        when(userMapper.selectById(1L)).thenReturn(buildUser(1L, "admin"));
        Role role = new Role();
        role.setRoleCode("USER");
        when(roleMapper.selectRolesByUserId(1L)).thenReturn(List.of(role));
        when(jwtTokenProvider.createAccessToken(any())).thenReturn("new-access-token");
        when(jwtTokenProvider.createRefreshToken(any())).thenReturn(newToken);
        when(jwtTokenProvider.getExpiration(newToken)).thenReturn(LocalDateTime.now().plusDays(7));
        when(jwtTokenProvider.getAccessTokenTtlSeconds()).thenReturn(3600L);

        AuthTokenResponse response = authService.refresh(oldToken);

        assertEquals("new-access-token", response.getAccessToken());
        assertEquals(newToken, response.getRefreshToken());
        assertEquals(1, dbToken.getRevoked());
        assertNotEquals(oldToken, dbToken.getToken());
        assertEquals(64, dbToken.getToken().length());
        ArgumentCaptor<RefreshToken> tokenCaptor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenMapper).insert(tokenCaptor.capture());
        assertNotEquals(newToken, tokenCaptor.getValue().getToken());
        assertEquals(64, tokenCaptor.getValue().getToken().length());
    }

    @Test
    void refresh_missingHashedToken_doesNotFallbackToPlaintextToken() {
        String oldToken = "old-refresh-token";
        when(jwtTokenProvider.validateToken(oldToken)).thenReturn(true);
        when(jwtTokenProvider.getTokenType(oldToken)).thenReturn(JwtTokenProvider.TOKEN_TYPE_REFRESH);
        when(refreshTokenMapper.selectOne(any())).thenReturn(null);

        assertThrows(BadCredentialsException.class, () -> authService.refresh(oldToken));
        verify(refreshTokenMapper, times(1)).selectOne(any());
    }

    // =========== logout() ===========
    // Note: logout() uses LambdaUpdateWrapper which requires MyBatis-Plus entity cache.
    // This cannot be tested in a pure unit test environment.
    // Covered by integration tests.

    // =========== Helper ===========

    private User buildUser(Long id, String username) {
        User user = new User();
        user.setId(id);
        user.setUsername(username);
        user.setDisplayName(username);
        user.setEmail(username + "@test.com");
        user.setStatus(1);
        user.setTenantId(1L);
        return user;
    }
}
