package com.crypto.api.websocket;

import com.crypto.api.security.AuthContext;
import com.crypto.api.security.JwtAccessAuthentication;
import com.crypto.api.security.JwtRevocationService;
import com.crypto.api.security.RevocationStoreUnavailableException;
import com.crypto.api.security.TokenRevokedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("WebSocketSessionRegistry（N-06）")
class WebSocketSessionRegistryTest {

    private final JwtRevocationService revocation = mock(JwtRevocationService.class);
    private final JwtAccessAuthentication authentication = mock(JwtAccessAuthentication.class);
    private final AtomicLong now = new AtomicLong(1_000_000L);
    private final WebSocketSessionRegistry registry = new WebSocketSessionRegistry(revocation, authentication, now::get);

    private WebSocketSession session(String id, String jti, long expiresAt) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        registry.opened(session);
        register(id, jti, expiresAt, 7L, null);
        return session;
    }

    private void register(String id, String jti, long expiresAt, Long userId, Long issuedAt) {
        AuthContext account = AuthContext.builder().userId(userId).tenantId(1L).roles(List.of("ROLE_ADMIN")).build();
        when(authentication.currentAccount(userId)).thenReturn(account);
        registry.authenticated(id, new JwtAccessAuthentication.Access(null, account, jti, expiresAt, issuedAt));
    }

    @Test
    @DisplayName("本实例吊销令牌时立即断开用它建立的会话，其他会话不受影响")
    void revocationClosesSessionsOfThatToken() throws Exception {
        WebSocketSession mine = session("s-1", "jti-a", 2_000_000L);
        WebSocketSession other = session("s-2", "jti-b", 2_000_000L);

        registry.onRevoked(new TokenRevokedEvent("jti-a"));

        verify(mine).close(WebSocketSessionRegistry.TOKEN_ENDED);
        verify(other, never()).close(org.mockito.ArgumentMatchers.any());
        assertThat(registry.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("FR-26：登出所有设备时断开该用户在水位及之前建立的会话，之后签发的令牌与其他用户不受影响")
    void signingOutEverywhereClosesThatUsersEarlierSessions() throws Exception {
        WebSocketSession earlier = mock(WebSocketSession.class);
        when(earlier.getId()).thenReturn("s-1");
        registry.opened(earlier);
        register("s-1", "jti-a", 2_000_000L, 42L, 100L);
        WebSocketSession later = mock(WebSocketSession.class);
        when(later.getId()).thenReturn("s-2");
        registry.opened(later);
        register("s-2", "jti-b", 2_000_000L, 42L, 201L);
        WebSocketSession someoneElse = mock(WebSocketSession.class);
        when(someoneElse.getId()).thenReturn("s-3");
        registry.opened(someoneElse);
        register("s-3", "jti-c", 2_000_000L, 7L, 100L);

        registry.onUserRevoked(new com.crypto.api.security.UserTokensRevokedEvent(42L, 200L));

        verify(earlier).close(WebSocketSessionRegistry.TOKEN_ENDED);
        verify(later, never()).close(org.mockito.ArgumentMatchers.any());
        verify(someoneElse, never()).close(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("FR-26：巡检按用户水位断开（覆盖在其他实例上的登出所有设备）")
    void sweepClosesSessionsBelowTheUsersWatermark() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("s-1");
        registry.opened(session);
        register("s-1", "jti-a", 2_000_000L, 42L, 100L);
        when(revocation.isRevoked("jti-a")).thenReturn(false);
        when(revocation.isRevokedForUser(42L, new java.util.Date(100_000L))).thenReturn(true);

        registry.sweep();

        verify(session).close(WebSocketSessionRegistry.TOKEN_ENDED);
    }

    @Test
    @DisplayName("巡检断开过期或在别处被吊销的会话")
    void sweepClosesExpiredAndRevokedSessions() throws Exception {
        WebSocketSession expired = session("s-1", "jti-a", 999_999L);
        WebSocketSession revoked = session("s-2", "jti-b", 2_000_000L);
        WebSocketSession fine = session("s-3", "jti-c", 2_000_000L);
        when(revocation.isRevoked("jti-b")).thenReturn(true);
        when(revocation.isRevoked("jti-c")).thenReturn(false);

        registry.sweep();

        verify(expired).close(WebSocketSessionRegistry.TOKEN_ENDED);
        verify(revoked).close(WebSocketSessionRegistry.TOKEN_ENDED);
        verify(fine, never()).close(org.mockito.ArgumentMatchers.any());
        assertThat(registry.canSubscribe("s-3")).isTrue();
    }

    @Test
    void roleChangeInvalidatesSubscriptionsAndClosesAllSessionsOfTheAccount() throws Exception {
        WebSocketSession first = session("s-1", "jti-a", 2_000_000L);
        WebSocketSession second = session("s-2", "jti-b", 2_000_000L);
        when(authentication.currentAccount(7L)).thenReturn(AuthContext.builder()
                .userId(7L).tenantId(1L).roles(List.of("ROLE_USER")).build());

        assertThat(registry.canSubscribe("s-1")).isFalse();
        registry.sweep();

        verify(first).close(WebSocketSessionRegistry.TOKEN_ENDED);
        verify(second).close(WebSocketSessionRegistry.TOKEN_ENDED);
        verify(authentication, org.mockito.Mockito.times(2)).currentAccount(7L);
    }

    @Test
    @DisplayName("吊销存储不可用时巡检不断开（无法确认）；过期的照样断开")
    void sweepKeepsSessionsWhenTheStoreIsDown() throws Exception {
        WebSocketSession live = session("s-1", "jti-a", 2_000_000L);
        when(revocation.isRevoked("jti-a")).thenThrow(new RevocationStoreUnavailableException("down", null));

        WebSocketSession expired = session("s-2", "jti-b", 999_999L);
        registry.sweep();
        verify(live, never()).close(org.mockito.ArgumentMatchers.any());
        verify(expired).close(WebSocketSessionRegistry.TOKEN_ENDED);

        now.set(2_000_000L);
        assertThat(registry.canSubscribe("s-1")).isFalse();
        registry.sweep();
        verify(live).close(WebSocketSessionRegistry.TOKEN_ENDED);
    }

    @Test
    @DisplayName("断开的会话移出登记")
    void closedSessionsAreForgotten() {
        session("s-1", "jti-a", 2_000_000L);
        registry.closed("s-1");

        assertThat(registry.size()).isZero();
        assertThat(registry.canSubscribe("s-1")).isFalse();
    }
}
