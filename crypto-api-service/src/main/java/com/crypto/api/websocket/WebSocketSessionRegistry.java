package com.crypto.api.websocket;

import com.crypto.api.security.AuthContext;
import com.crypto.api.security.JwtAccessAuthentication;
import com.crypto.api.security.JwtRevocationService;
import com.crypto.api.security.RevocationStoreUnavailableException;
import com.crypto.api.security.TokenRevokedEvent;
import com.crypto.api.security.UserTokensRevokedEvent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** 追踪实时会话，令牌失效或账户授权变化后关闭既有订阅。 */
@Slf4j
public class WebSocketSessionRegistry {

    static final CloseStatus TOKEN_ENDED = CloseStatus.POLICY_VIOLATION.withReason("token revoked or expired");

    private record Tracked(WebSocketSession session, AuthContext account, String jti,
                           long expiresAtMs, Long issuedAtSecond) {
    }

    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, Tracked> authenticated = new ConcurrentHashMap<>();
    private final JwtRevocationService revocationService;
    private final JwtAccessAuthentication accessAuthentication;
    private final LongSupplier clock;

    public WebSocketSessionRegistry(JwtRevocationService revocationService, JwtAccessAuthentication accessAuthentication) {
        this(revocationService, accessAuthentication, System::currentTimeMillis);
    }

    WebSocketSessionRegistry(JwtRevocationService revocationService, JwtAccessAuthentication accessAuthentication,
            LongSupplier clock) {
        this.revocationService = revocationService;
        this.accessAuthentication = accessAuthentication;
        this.clock = clock;
    }

    /** 传输层会话建立（STOMP CONNECT 之前）。 */
    public void opened(WebSocketSession session) {
        sessions.put(session.getId(), session);
    }

    public boolean authenticated(String sessionId, JwtAccessAuthentication.Access access) {
        if (sessionId == null) {
            return false;
        }
        WebSocketSession session = sessions.get(sessionId);
        return session != null && authenticated.putIfAbsent(sessionId,
                new Tracked(session, access.account(), access.jti(), access.expiresAtMs(), access.issuedAtSecond())) == null;
    }

    public void closed(String sessionId) {
        sessions.remove(sessionId);
        authenticated.remove(sessionId);
    }

    @EventListener
    public void onRevoked(TokenRevokedEvent event) {
        authenticated.values().stream()
                .filter(tracked -> tracked.jti().equals(event.jti()))
                .toList()
                .forEach(this::close);
    }

    @EventListener
    public void onUserRevoked(UserTokensRevokedEvent event) {
        authenticated.values().stream()
                .filter(tracked -> event.userId().equals(tracked.account().getUserId())
                        && (tracked.issuedAtSecond() == null || tracked.issuedAtSecond() <= event.cutoffEpochSecond()))
                .toList()
                .forEach(this::close);
    }

    public boolean canSubscribe(String sessionId) {
        if (sessionId == null) {
            return false;
        }
        Tracked tracked = authenticated.get(sessionId);
        if (tracked == null || tracked.expiresAtMs() <= clock.getAsLong()) {
            return false;
        }
        try {
            return !revoked(tracked)
                    && tracked.account().equals(accessAuthentication.currentAccount(tracked.account().getUserId()));
        } catch (RevocationStoreUnavailableException | DataAccessException unavailable) {
            return false;
        }
    }

    @Scheduled(fixedDelayString = "${crypto.websocket.session-sweep-interval-ms:15000}")
    public void sweep() {
        long now = clock.getAsLong();
        Map<Long, Optional<AuthContext>> accounts = new HashMap<>();
        boolean revocationAvailable = true;
        for (Tracked tracked : authenticated.values().stream().toList()) {
            if (tracked.expiresAtMs() <= now) {
                close(tracked);
                continue;
            }
            Long userId = tracked.account().getUserId();
            AuthContext current = accounts.computeIfAbsent(userId, this::lookupAccount).orElse(null);
            if (!tracked.account().equals(current)) {
                close(tracked);
                continue;
            }
            if (revocationAvailable) {
                try {
                    if (revoked(tracked)) {
                        close(tracked);
                    }
                } catch (RevocationStoreUnavailableException unavailable) {
                    // Redis 故障时仍要检查其他会话的到期时间和账户授权。
                    revocationAvailable = false;
                }
            }
        }
    }

    private Optional<AuthContext> lookupAccount(Long userId) {
        try {
            return Optional.ofNullable(accessAuthentication.currentAccount(userId));
        } catch (DataAccessException unavailable) {
            log.warn("实时会话无法确认当前账户: type={}", unavailable.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private boolean revoked(Tracked tracked) {
        return revocationService.isRevoked(tracked.jti())
                || revocationService.isRevokedForUser(tracked.account().getUserId(),
                        tracked.issuedAtSecond() == null ? null : new java.util.Date(tracked.issuedAtSecond() * 1000L));
    }

    int size() {
        return authenticated.size();
    }

    private void close(Tracked tracked) {
        String sessionId = tracked.session().getId();
        if (!authenticated.remove(sessionId, tracked)) {
            return;
        }
        sessions.remove(sessionId, tracked.session());
        try {
            tracked.session().close(TOKEN_ENDED);
        } catch (IOException ex) {
            log.debug("WebSocket session already gone: sessionId={}", tracked.session().getId());
        }
    }
}
