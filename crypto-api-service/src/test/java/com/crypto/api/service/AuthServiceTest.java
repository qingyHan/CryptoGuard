package com.crypto.api.service;

import com.crypto.api.dto.auth.AuthTokenResponse;
import com.crypto.api.dto.auth.LoginRequest;
import com.crypto.api.entity.RefreshToken;
import com.crypto.api.entity.Role;
import com.crypto.api.entity.User;
import com.crypto.api.repository.RefreshTokenMapper;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.security.JwtRevocationService;
import com.crypto.api.security.JwtTokenProvider;
import com.crypto.api.security.RevocationStoreUnavailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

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
    private JwtRevocationService revocation;
    private PlatformTransactionManager transactionManager;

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
        revocation = mock(JwtRevocationService.class);
        transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());

        authService = new AuthService(authManager, userMapper, roleMapper, userRoleMapper, tenantMapper,
                refreshTokenMapper, jwtTokenProvider, passwordEncoder, revocation, transactionManager);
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
        when(refreshTokenMapper.insert((RefreshToken) any())).thenReturn(1);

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
    void login_authFails_legacyPasswordIsRejected() {
        LoginRequest req = new LoginRequest();
        req.setUsername("legacy");
        req.setPassword("plaintext123");

        when(authManager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));

        // 旧记录中的明文 password_hash 不得被比较或自动迁移。
        User user = buildUser(2L, "legacy");
        user.setPasswordHash("plaintext123");
        when(userMapper.selectOne(any())).thenReturn(user);
        assertThrows(BadCredentialsException.class, () -> authService.login(req));
        verify(userMapper, never()).updateById((User) any());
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
        when(refreshTokenMapper.update(isNull(), any())).thenAnswer(invocation -> {
            dbToken.setRevoked(1);
            return 1;
        });
        Role role = new Role();
        role.setRoleCode("USER");
        when(roleMapper.selectRolesByUserId(1L)).thenReturn(List.of(role));
        when(jwtTokenProvider.createAccessToken(any())).thenReturn("new-access-token");
        when(jwtTokenProvider.createRefreshToken(any())).thenReturn(newToken);
        when(jwtTokenProvider.getExpiration(newToken)).thenReturn(LocalDateTime.now().plusDays(7));
        when(jwtTokenProvider.getAccessTokenTtlSeconds()).thenReturn(3600L);
        when(refreshTokenMapper.insert((RefreshToken) any())).thenReturn(1);

        AuthTokenResponse response = authService.refresh(oldToken);

        assertEquals("new-access-token", response.getAccessToken());
        assertEquals(newToken, response.getRefreshToken());
        assertEquals(1, dbToken.getRevoked());
        verify(refreshTokenMapper).update(isNull(), any());
        ArgumentCaptor<RefreshToken> tokenCaptor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenMapper).insert(tokenCaptor.capture());
        assertNotEquals(newToken, tokenCaptor.getValue().getToken());
        assertEquals(64, tokenCaptor.getValue().getToken().length());
        verify(revocation).requireAvailable();
        verify(revocation, never()).revoke(any(), any());
        verify(transactionManager).commit(any());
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

    // =========== 吊销存储不可用（FR-50） ===========

    @Test
    void login_revocationStoreDown_issuesNoTokens() {
        JwtRevocationService revocation = mock(JwtRevocationService.class);
        AuthService service = new AuthService(authManager, userMapper, roleMapper, userRoleMapper, tenantMapper,
                refreshTokenMapper, jwtTokenProvider, passwordEncoder, revocation, transactionManager);
        LoginRequest req = new LoginRequest();
        req.setUsername("admin");
        req.setPassword("pass123");
        when(authManager.authenticate(any())).thenReturn(mock(Authentication.class));
        when(userMapper.selectOne(any())).thenReturn(buildUser(1L, "admin"));
        doThrow(new RevocationStoreUnavailableException("redis down", null)).when(revocation).requireAvailable();

        assertThrows(RevocationStoreUnavailableException.class, () -> service.login(req));
        verify(jwtTokenProvider, never()).createAccessToken(any());
        verify(refreshTokenMapper, never()).insert((RefreshToken) any());
    }

    @Test
    void login_wrongPassword_staysUnauthorizedEvenWhenStoreIsDown() {
        JwtRevocationService revocation = mock(JwtRevocationService.class);
        AuthService service = new AuthService(authManager, userMapper, roleMapper, userRoleMapper, tenantMapper,
                refreshTokenMapper, jwtTokenProvider, passwordEncoder, revocation, transactionManager);
        LoginRequest req = new LoginRequest();
        req.setUsername("admin");
        req.setPassword("wrong");
        when(authManager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));

        assertThrows(BadCredentialsException.class, () -> service.login(req));
        verify(revocation, never()).requireAvailable();
    }

    @Test
    void refresh_revocationStoreDown_keepsTheOldRefreshTokenUsable() {
        JwtRevocationService revocation = mock(JwtRevocationService.class);
        AuthService service = new AuthService(authManager, userMapper, roleMapper, userRoleMapper, tenantMapper,
                refreshTokenMapper, jwtTokenProvider, passwordEncoder, revocation, transactionManager);
        String oldToken = "old-refresh-token";
        when(jwtTokenProvider.validateToken(oldToken)).thenReturn(true);
        when(jwtTokenProvider.getTokenType(oldToken)).thenReturn(JwtTokenProvider.TOKEN_TYPE_REFRESH);
        when(jwtTokenProvider.getUserId(oldToken)).thenReturn(1L);
        when(refreshTokenMapper.selectOne(any())).thenReturn(RefreshToken.builder()
                .id(10L).userId(1L).token("hash").expiresAt(LocalDateTime.now().plusDays(1)).revoked(0).build());
        when(userMapper.selectById(1L)).thenReturn(buildUser(1L, "admin"));
        doThrow(new RevocationStoreUnavailableException("redis down", null)).when(revocation).requireAvailable();

        assertThrows(RevocationStoreUnavailableException.class, () -> service.refresh(oldToken));
        // 旧 refresh 令牌没有被作废：存储恢复后仍可刷新，不必重新登录
        verify(refreshTokenMapper, never()).update(isNull(), any());
        verify(jwtTokenProvider, never()).createAccessToken(any());
    }

    // =========== logout() ===========

    @Test
    void logout_revocationStoreDown_stillEndsTheRefreshTokenAndSaysTheAccessTokenWasNotRevoked() {
        // LambdaUpdateWrapper 需要实体元数据；单测中手动初始化（运行时由 MyBatis-Plus 自动完成）
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(RefreshToken.class) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                    RefreshToken.class);
        }
        JwtRevocationService revocation = mock(JwtRevocationService.class);
        AuthService service = new AuthService(authManager, userMapper, roleMapper, userRoleMapper, tenantMapper,
                refreshTokenMapper, jwtTokenProvider, passwordEncoder, revocation, transactionManager);
        when(jwtTokenProvider.validateToken(anyString())).thenReturn(true);
        when(jwtTokenProvider.getJti(anyString())).thenReturn("jti-1");
        when(jwtTokenProvider.getExpiration(anyString())).thenReturn(LocalDateTime.now().plusHours(1));
        doThrow(new RevocationStoreUnavailableException("redis down", null)).when(revocation).revoke(any(), any());

        // FR-50：吊销写不进去时不再静默成功；refresh 令牌在库中照常作废，两个令牌都尝试吊销
        assertThrows(RevocationStoreUnavailableException.class, () -> service.logout("refresh", "access"));
        verify(refreshTokenMapper).update(isNull(), any());
        verify(revocation, times(2)).revoke(any(), any());
    }

    @Test
    void logoutAll_endsEveryRefreshTokenOfTheUserAndEveryAccessTokenIssuedSoFar() {
        // FR-26
        initRefreshTokenTableInfo();
        JwtRevocationService revocation = mock(JwtRevocationService.class);
        AuthService service = new AuthService(authManager, userMapper, roleMapper, userRoleMapper, tenantMapper,
                refreshTokenMapper, jwtTokenProvider, passwordEncoder, revocation, transactionManager);
        when(jwtTokenProvider.getRefreshTokenTtlSeconds()).thenReturn(604_800L);

        service.logoutAll(42L);

        verify(refreshTokenMapper).update(isNull(), any());
        verify(revocation).revokeAllForUser(org.mockito.ArgumentMatchers.eq(42L), any(java.time.Instant.class),
                org.mockito.ArgumentMatchers.eq(java.time.Duration.ofSeconds(604_800L)));
    }

    @Test
    void logoutAll_revocationStoreDown_stillEndsTheRefreshTokensAndSaysSo() {
        initRefreshTokenTableInfo();
        JwtRevocationService revocation = mock(JwtRevocationService.class);
        AuthService service = new AuthService(authManager, userMapper, roleMapper, userRoleMapper, tenantMapper,
                refreshTokenMapper, jwtTokenProvider, passwordEncoder, revocation, transactionManager);
        when(jwtTokenProvider.getRefreshTokenTtlSeconds()).thenReturn(604_800L);
        doThrow(new RevocationStoreUnavailableException("redis down", null))
                .when(revocation).revokeAllForUser(any(), any(), any());

        assertThrows(RevocationStoreUnavailableException.class, () -> service.logoutAll(42L));
        verify(refreshTokenMapper).update(isNull(), any());
    }

    @Test
    void refresh_lostRotation_returnsNoTokensAndRollsBack() {
        prepareRefresh();
        when(refreshTokenMapper.update(isNull(), any())).thenReturn(0);
        assertThrows(BadCredentialsException.class, () -> authService.refresh("old"));
        verify(refreshTokenMapper, never()).insert((RefreshToken) any());
        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
    }

    @Test
    void refresh_replacementNotPersisted_rollsBackOldRevocation() {
        prepareRefresh();
        when(refreshTokenMapper.update(isNull(), any())).thenReturn(1);
        when(refreshTokenMapper.insert((RefreshToken) any())).thenReturn(0);
        assertThrows(IllegalStateException.class, () -> authService.refresh("old"));
        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
    }

    @Test
    void refresh_ownerMismatch_doesNotIssueTokensOrAccessRedis() {
        prepareRefresh();
        when(jwtTokenProvider.getUserId("old")).thenReturn(99L);
        assertThrows(BadCredentialsException.class, () -> authService.refresh("old"));
        verifyNoInteractions(revocation);
        verify(refreshTokenMapper, never()).update(isNull(), any());
        verify(jwtTokenProvider, never()).createAccessToken(any());
    }

    private void prepareRefresh() {
        when(jwtTokenProvider.validateToken("old")).thenReturn(true);
        when(jwtTokenProvider.getTokenType("old")).thenReturn(JwtTokenProvider.TOKEN_TYPE_REFRESH);
        when(jwtTokenProvider.getUserId("old")).thenReturn(1L);
        when(refreshTokenMapper.selectOne(any())).thenReturn(RefreshToken.builder()
                .id(10L).userId(1L).revoked(0).build());
        when(userMapper.selectById(1L)).thenReturn(buildUser(1L, "admin"));
        when(roleMapper.selectRolesByUserId(1L)).thenReturn(List.of());
        when(jwtTokenProvider.createAccessToken(any())).thenReturn("access");
        when(jwtTokenProvider.createRefreshToken(any())).thenReturn("replacement");
        when(jwtTokenProvider.getExpiration("replacement")).thenReturn(LocalDateTime.now().plusDays(7));
    }

    @Test
    void login_providerFailureKeepsItsFailureTypeAndDoesNotIssueTokens() {
        var request = new LoginRequest();
        request.setUsername("synthetic-user");
        request.setPassword("synthetic-pass");
        for (RuntimeException failure : List.of(
                new InternalAuthenticationServiceException("synthetic private provider failure"),
                new DataAccessResourceFailureException("synthetic private database failure"))) {
            doThrow(failure).when(authManager).authenticate(any());
            assertSame(failure, assertThrows(RuntimeException.class, () -> authService.login(request)));
        }
        verifyNoInteractions(userMapper, roleMapper, refreshTokenMapper, jwtTokenProvider, revocation);
    }

    private static void initRefreshTokenTableInfo() {
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(RefreshToken.class) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                    RefreshToken.class);
        }
    }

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
