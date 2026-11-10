package com.crypto.api.security;

import com.crypto.api.entity.User;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.UserMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.MalformedJwtException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class JwtAuthenticationFilterTest {

    private final JwtTokenProvider tokenProvider = mock(JwtTokenProvider.class);
    private final JwtRevocationService revocationService = mock(JwtRevocationService.class);
    private final UserMapper users = mock(UserMapper.class);
    private final JwtAuthenticationFilter filter =
            new JwtAuthenticationFilter(new JwtAccessAuthentication(
                    tokenProvider, revocationService, users, mock(RoleMapper.class)));

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void validAccessTokenIsParsedOnlyOnce() throws Exception {
        String token = "signed-token";
        Claims claims = mock(Claims.class);
        when(tokenProvider.parseClaims(token)).thenReturn(claims);
        when(claims.get(JwtTokenProvider.CLAIM_TOKEN_TYPE, String.class))
                .thenReturn(JwtTokenProvider.TOKEN_TYPE_ACCESS);
        when(claims.getId()).thenReturn("jti-1");
        when(claims.getSubject()).thenReturn("alice");
        when(claims.get(JwtTokenProvider.CLAIM_USER_ID)).thenReturn(42L);
        when(claims.getExpiration()).thenReturn(new java.util.Date());
        when(users.selectById(42L)).thenReturn(User.builder().id(42L).tenantId(7L).username("alice").status(1).build());
        when(revocationService.isRevoked("jti-1")).thenReturn(false);

        MockHttpServletRequest request = requestWithBearer(token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilterInternal(
                request,
                response,
                new MockFilterChain());

        var authentication = SecurityContextHolder.getContext().getAuthentication();
        assertNotNull(authentication);
        assertEquals("alice", authentication.getName());
        AuthContext details = (AuthContext) authentication.getDetails();
        assertEquals(42L, details.getUserId());
        assertEquals(7L, details.getTenantId());
        assertEquals(List.of("ROLE_USER"), details.getRoles());
        verify(tokenProvider, times(1)).parseClaims(token);
        verifyNoMoreInteractions(tokenProvider);
        verify(revocationService).isRevoked("jti-1");

        // 异步派发可能清空线程上下文，但同一个请求必须能恢复认证，且不能泄漏到下一个请求。
        SecurityContextHolder.clearContext();
        var repository = new RequestAttributeSecurityContextRepository();
        assertEquals("alice", repository.loadDeferredContext(request).get()
                .getAuthentication().getName());
        assertNull(request.getSession(false));
        assertNull(repository.loadDeferredContext(new MockHttpServletRequest()).get().getAuthentication());
    }

    @Test
    void aTokenIssuedBeforeTheUserSignedOutEverywhereIsNotAccepted() throws Exception {
        // FR-26：jti 未在黑名单，但签发早于该用户「登出所有设备」的水位
        String token = "signed-token";
        Claims claims = mock(Claims.class);
        java.util.Date issuedAt = new java.util.Date(1_700_000_000_000L);
        when(tokenProvider.parseClaims(token)).thenReturn(claims);
        when(claims.get(JwtTokenProvider.CLAIM_TOKEN_TYPE, String.class))
                .thenReturn(JwtTokenProvider.TOKEN_TYPE_ACCESS);
        when(claims.getId()).thenReturn("jti-9");
        when(claims.getIssuedAt()).thenReturn(issuedAt);
        when(claims.getSubject()).thenReturn("alice");
        when(claims.get(JwtTokenProvider.CLAIM_USER_ID)).thenReturn(42L);
        when(revocationService.isRevoked("jti-9")).thenReturn(false);
        when(revocationService.isRevokedForUser(42L, issuedAt)).thenReturn(true);

        filter.doFilterInternal(requestWithBearer(token), new MockHttpServletResponse(), new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void activeUserWithoutTenantCannotAuthenticateEvenWithTenantClaim() throws Exception {
        Claims claims = mock(Claims.class);
        when(tokenProvider.parseClaims("signed-token")).thenReturn(claims);
        when(claims.get(JwtTokenProvider.CLAIM_TOKEN_TYPE, String.class))
                .thenReturn(JwtTokenProvider.TOKEN_TYPE_ACCESS);
        when(claims.getId()).thenReturn("jti-1");
        when(claims.getSubject()).thenReturn("alice");
        when(claims.get(JwtTokenProvider.CLAIM_USER_ID)).thenReturn(42L);
        when(claims.get(JwtTokenProvider.CLAIM_TENANT_ID)).thenReturn(7L);
        when(claims.getExpiration()).thenReturn(new java.util.Date());
        when(users.selectById(42L)).thenReturn(User.builder().id(42L).status(1).build());

        filter.doFilterInternal(requestWithBearer("signed-token"), new MockHttpServletResponse(),
                new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        verify(claims, never()).get(JwtTokenProvider.CLAIM_TENANT_ID);
    }

    @Test
    void unavailableRevocationStoreIsServiceUnavailableNotAnonymous() throws Exception {
        // FR-50：无法确认令牌未被吊销时，不放行（不是 200），也不按匿名继续（不是 401、前端不清会话）
        String token = "signed-token";
        Claims claims = mock(Claims.class);
        when(tokenProvider.parseClaims(token)).thenReturn(claims);
        when(claims.get(JwtTokenProvider.CLAIM_TOKEN_TYPE, String.class))
                .thenReturn(JwtTokenProvider.TOKEN_TYPE_ACCESS);
        when(claims.getId()).thenReturn("jti-1");
        when(claims.get(JwtTokenProvider.CLAIM_USER_ID)).thenReturn(42L);
        when(revocationService.isRevoked("jti-1"))
                .thenThrow(new RevocationStoreUnavailableException("redis down", null));
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilterInternal(requestWithBearer(token), response, chain);

        assertEquals(503, response.getStatus());
        assertEquals("5", response.getHeader("Retry-After"));
        assertTrue(response.getContentAsString().contains("\"code\":20003"));
        assertNull(chain.getRequest(), "不得继续进入授权链（否则成了匿名请求）");
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void malformedTokenContinuesWithoutAuthentication() throws Exception {
        String token = "malformed-token";
        when(tokenProvider.parseClaims(token)).thenThrow(new MalformedJwtException("malformed"));

        filter.doFilterInternal(
                requestWithBearer(token),
                new MockHttpServletResponse(),
                new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        verify(tokenProvider, times(1)).parseClaims(token);
        verifyNoMoreInteractions(tokenProvider);
        verify(revocationService, never()).isRevoked(org.mockito.ArgumentMatchers.any());
    }

    private static MockHttpServletRequest requestWithBearer(String token) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }
}
