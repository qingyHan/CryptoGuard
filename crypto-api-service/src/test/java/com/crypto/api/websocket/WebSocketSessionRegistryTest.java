package com.crypto.api.websocket;

import com.crypto.api.security.JwtRevocationService;
import com.crypto.api.security.RevocationStoreUnavailableException;
import com.crypto.api.security.TokenRevokedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("WebSocketSessionRegistry（N-06）")
class WebSocketSessionRegistryTest {

    private final JwtRevocationService revocation = mock(JwtRevocationService.class);
    private final AtomicLong now = new AtomicLong(1_000_000L);
    private final WebSocketSessionRegistry registry = new WebSocketSessionRegistry(revocation, now::get);

    private WebSocketSession session(String id, String jti, long expiresAt) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        registry.opened(session);
        registry.authenticated(id, jti, expiresAt);
        return session;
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
        assertThat(registry.expired("s-3")).isFalse();
    }

    @Test
    @DisplayName("吊销存储不可用时巡检不断开（无法确认）；过期的照样断开")
    void sweepKeepsSessionsWhenTheStoreIsDown() throws Exception {
        WebSocketSession live = session("s-1", "jti-a", 2_000_000L);
        when(revocation.isRevoked("jti-a")).thenThrow(new RevocationStoreUnavailableException("down", null));

        registry.sweep();
        verify(live, never()).close(org.mockito.ArgumentMatchers.any());

        now.set(2_000_000L);
        assertThat(registry.expired("s-1")).isTrue();
        registry.sweep();
        verify(live).close(WebSocketSessionRegistry.TOKEN_ENDED);
    }

    @Test
    @DisplayName("断开的会话移出登记")
    void closedSessionsAreForgotten() {
        session("s-1", "jti-a", 2_000_000L);
        registry.closed("s-1");

        assertThat(registry.size()).isZero();
        assertThat(registry.expired("s-1")).isFalse();
    }
}
