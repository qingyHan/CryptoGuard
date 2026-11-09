package com.crypto.api.websocket;

import com.crypto.api.security.JwtRevocationService;
import com.crypto.api.security.RevocationStoreUnavailableException;
import com.crypto.api.security.TokenRevokedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 已建立的 WebSocket 会话与其认证令牌（N-06）。
 *
 * <p>STOMP 只在 CONNECT 时鉴权，此后服务端推送不再经过入站通道：登出或令牌过期后，已有会话仍会持续收到推送。
 * 这里记下每个会话的 jti 与过期时间，并在三处断开：令牌在本实例被吊销时（{@link TokenRevokedEvent}）立即断开；
 * 周期巡检时，按吊销存储（覆盖在其他实例登出的令牌）与过期时间断开；SUBSCRIBE 时由入站拦截器拒绝。</p>
 *
 * <p>吊销存储不可用时巡检不断开任何会话：已有会话可能多收一段推送，但新的订阅会被拒绝（fail-closed）；
 * 存储恢复后的第一次巡检断开其中已吊销的会话。</p>
 */
@Slf4j
public class WebSocketSessionRegistry {

    static final CloseStatus TOKEN_ENDED = CloseStatus.POLICY_VIOLATION.withReason("token revoked or expired");

    /** {@code userId} 与 {@code issuedAtSecond} 用于用户级吊销水位（FR-26）；不知道时为 null。 */
    private record Tracked(WebSocketSession session, String jti, long expiresAtMs, Long userId, Long issuedAtSecond) {
    }

    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, Tracked> authenticated = new ConcurrentHashMap<>();
    private final JwtRevocationService revocationService;
    private final LongSupplier clock;

    public WebSocketSessionRegistry(JwtRevocationService revocationService) {
        this(revocationService, System::currentTimeMillis);
    }

    WebSocketSessionRegistry(JwtRevocationService revocationService, LongSupplier clock) {
        this.revocationService = revocationService;
        this.clock = clock;
    }

    /** 传输层会话建立（STOMP CONNECT 之前）。 */
    public void opened(WebSocketSession session) {
        sessions.put(session.getId(), session);
    }

    /** STOMP CONNECT 鉴权通过后，记下该会话所用令牌。 */
    public void authenticated(String sessionId, String jti, long expiresAtMs) {
        authenticated(sessionId, jti, expiresAtMs, null, null);
    }

    /** 同上，并记下令牌的用户与签发时间（秒），以便按「登出所有设备」断开（FR-26）。 */
    public void authenticated(String sessionId, String jti, long expiresAtMs, Long userId, Long issuedAtSecond) {
        WebSocketSession session = sessions.get(sessionId);
        if (session != null) {
            authenticated.put(sessionId, new Tracked(session, jti, expiresAtMs, userId, issuedAtSecond));
        }
    }

    public void closed(String sessionId) {
        sessions.remove(sessionId);
        authenticated.remove(sessionId);
    }

    /** 会话的令牌已过期。 */
    public boolean expired(String sessionId) {
        Tracked tracked = authenticated.get(sessionId);
        return tracked != null && tracked.expiresAtMs() <= clock.getAsLong();
    }

    @EventListener
    public void onRevoked(TokenRevokedEvent event) {
        authenticated.values().stream()
                .filter(tracked -> tracked.jti().equals(event.jti()))
                .toList()
                .forEach(this::close);
    }

    @EventListener
    public void onUserRevoked(com.crypto.api.security.UserTokensRevokedEvent event) {
        authenticated.values().stream()
                .filter(tracked -> event.userId().equals(tracked.userId())
                        && (tracked.issuedAtSecond() == null || tracked.issuedAtSecond() <= event.cutoffEpochSecond()))
                .toList()
                .forEach(this::close);
    }

    /** 断开令牌已过期或已被吊销的会话。 */
    @Scheduled(fixedDelayString = "${crypto.websocket.session-sweep-interval-ms:15000}")
    public void sweep() {
        long now = clock.getAsLong();
        for (Tracked tracked : authenticated.values().stream().toList()) {
            if (tracked.expiresAtMs() <= now) {
                close(tracked);
                continue;
            }
            try {
                if (revocationService.isRevoked(tracked.jti()) || revokedForUser(tracked)) {
                    close(tracked);
                }
            } catch (RevocationStoreUnavailableException unavailable) {
                // 无法确认：保留已有会话（新的订阅照样被拒），存储恢复后再判断
                return;
            }
        }
    }

    private boolean revokedForUser(Tracked tracked) {
        return tracked.userId() != null && revocationService.isRevokedForUser(tracked.userId(),
                tracked.issuedAtSecond() == null ? null : new java.util.Date(tracked.issuedAtSecond() * 1000L));
    }

    /** 会话所用令牌已因「登出所有设备」失效（FR-26）；存储不可用时上抛，由调用方决定。 */
    public boolean revokedForUser(String sessionId) {
        Tracked tracked = authenticated.get(sessionId);
        return tracked != null && revokedForUser(tracked);
    }

    int size() {
        return authenticated.size();
    }

    private void close(Tracked tracked) {
        closed(tracked.session().getId());
        try {
            tracked.session().close(TOKEN_ENDED);
        } catch (IOException ex) {
            log.debug("WebSocket session already gone: sessionId={}", tracked.session().getId());
        }
    }
}
