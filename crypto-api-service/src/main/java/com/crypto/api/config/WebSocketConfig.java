package com.crypto.api.config;

import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.CloseStatus;
import org.springframework.context.annotation.Bean;
import com.crypto.api.websocket.WebSocketSessionRegistry;
import com.crypto.api.security.JwtTokenProvider;
import com.crypto.api.security.JwtRevocationService;
import com.crypto.api.security.AuthContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.lang.NonNull;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import jakarta.annotation.PostConstruct;
import java.util.List;

/**
 * WebSocket STOMP配置。
 *
 * <p>
 * 用于实时预警推送。支持 STOMP CONNECT 帧的 JWT 鉴权。
 */
@Slf4j
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final String DEFAULT_ORIGINS = "http://localhost:5173,http://localhost:3000,http://localhost:80";

    @Value("${websocket.allowed-origins:" + DEFAULT_ORIGINS + "}")
    private String allowedOrigins;

    /** CONNECT 时记下的令牌 jti，SUBSCRIBE 时据此复查吊销（N-06）。 */
    private static final String JTI_ATTRIBUTE = "cg.jti";

    private final JwtTokenProvider jwtTokenProvider;
    private final JwtRevocationService revocationService;
    private final WebSocketSessionRegistry sessionRegistry;

    public WebSocketConfig(JwtTokenProvider jwtTokenProvider, JwtRevocationService revocationService) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.revocationService = revocationService;
        this.sessionRegistry = new WebSocketSessionRegistry(revocationService);
    }

    /** 会话与令牌的登记：吊销事件与周期巡检据此断开令牌已失效的会话。 */
    @Bean
    public WebSocketSessionRegistry webSocketSessionRegistry() {
        return sessionRegistry;
    }

    @Override
    public void configureWebSocketTransport(@NonNull WebSocketTransportRegistration registration) {
        registration.addDecoratorFactory(handler -> new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(@NonNull WebSocketSession session) throws Exception {
                sessionRegistry.opened(session);
                super.afterConnectionEstablished(session);
            }

            @Override
            public void afterConnectionClosed(@NonNull WebSocketSession session, @NonNull CloseStatus closeStatus)
                    throws Exception {
                sessionRegistry.closed(session.getId());
                super.afterConnectionClosed(session, closeStatus);
            }
        });
    }

    /**
     * 启动时检查 CORS 配置是否仍在使用默认开发域名
     */
    @PostConstruct
    void validateCorsOrigins() {
        if (DEFAULT_ORIGINS.equals(allowedOrigins)) {
            log.warn("WebSocket 允许来源仍为默认开发域名 ({}). 生产环境请通过 CORS_ALLOWED_ORIGINS 环境变量配置真实域名", allowedOrigins);
        }
        if (allowedOrigins.contains("*")) {
            log.warn("WebSocket 允许来源包含通配符 '*', 存在安全风险，请限制为具体域名");
        }
    }

    /**
     * 配置消息代理
     */
    @Override
    public void configureMessageBroker(@NonNull MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue");
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
        log.info("WebSocket消息代理配置完成：/topic、/queue、/app");
    }

    /**
     * 注册STOMP端点
     */
    @Override
    @SuppressWarnings("null")
    public void registerStompEndpoints(@NonNull StompEndpointRegistry registry) {
        String[] origins = allowedOrigins.split(",");
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns(origins)
                .withSockJS();
        log.info("STOMP端点注册完成：/ws（支持SockJS, 允许来源: {}）", allowedOrigins);
    }

    /**
     * 配置客户端入站通道拦截器，实现 STOMP CONNECT 帧的 JWT 鉴权。
     * <p>
     * 客户端连接时需在 STOMP 头中传递 {@code Authorization: Bearer <token>}。
     * </p>
     */
    @Override
    public void configureClientInboundChannel(@NonNull ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(@NonNull Message<?> message, @NonNull MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (accessor != null && StompCommand.CONNECT.equals(accessor.getCommand())) {
                    String authHeader = accessor.getFirstNativeHeader("Authorization");
                    if (authHeader != null && authHeader.startsWith("Bearer ")) {
                        String token = authHeader.substring(7);
                         if (jwtTokenProvider.validateToken(token)
                                 && JwtTokenProvider.TOKEN_TYPE_ACCESS.equals(jwtTokenProvider.getTokenType(token))
                                 && jwtTokenProvider.getJti(token) != null
                                 && !jwtTokenProvider.getJti(token).isBlank()
                                 && !revocationService.isRevoked(jwtTokenProvider.getJti(token))
                                 && !revocationService.isRevokedForUser(jwtTokenProvider.getUserId(token),
                                         jwtTokenProvider.parseClaims(token).getIssuedAt())) {
                             String username = jwtTokenProvider.getUsername(token);
                             List<String> roles = jwtTokenProvider.getRoles(token).stream()
                                     .map(role -> role.startsWith("ROLE_") ? role : "ROLE_" + role.toUpperCase())
                                     .toList();
                             List<SimpleGrantedAuthority> authorities = roles.stream()
                                     .map(SimpleGrantedAuthority::new)
                                     .toList();

                             UsernamePasswordAuthenticationToken auth =
                                     new UsernamePasswordAuthenticationToken(username, null, authorities);
                             auth.setDetails(AuthContext.builder()
                                     .userId(jwtTokenProvider.getUserId(token))
                                     .tenantId(jwtTokenProvider.getTenantId(token))
                                     .username(username)
                                     .roles(roles)
                                     .build());
                             accessor.setUser(auth);
                             String jti = jwtTokenProvider.getJti(token);
                             if (accessor.getSessionAttributes() != null) {
                                 accessor.getSessionAttributes().put(JTI_ATTRIBUTE, jti);
                             }
                             java.util.Date issuedAt = jwtTokenProvider.parseClaims(token).getIssuedAt();
                             sessionRegistry.authenticated(accessor.getSessionId(), jti,
                                     jwtTokenProvider.getExpiration(token).toInstant(java.time.ZoneOffset.UTC).toEpochMilli(),
                                     jwtTokenProvider.getUserId(token),
                                     issuedAt == null ? null : issuedAt.toInstant().getEpochSecond());
                            log.debug("WebSocket STOMP CONNECT 鉴权成功: user={}", username);
                        } else {
                            log.warn("WebSocket STOMP CONNECT 鉴权失败: invalid JWT token");
                            throw new org.springframework.messaging.MessageDeliveryException("Invalid JWT token");
                        }
                    } else {
                        // 所有实时数据都要求已认证会话。
                        log.warn("WebSocket STOMP CONNECT 拒绝匿名连接：无 Authorization 头");
                        throw new org.springframework.messaging.MessageDeliveryException(
                                "WebSocket connection requires JWT authentication");
                    }
                }
                // 实时通道只负责服务端推送。客户端不能直接向 broker 主题注入伪造业务事件。
                if (accessor != null && StompCommand.SEND.equals(accessor.getCommand())) {
                    throw new org.springframework.messaging.MessageDeliveryException(
                            "Client SEND is disabled; use authenticated REST commands");
                }
                // 订阅访问范围必须来自认证主体，不能仅凭可猜测的主题路径。
                if (accessor != null && StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
                    // 订阅时复查令牌：CONNECT 之后登出或过期的会话不能再订阅（N-06）
                    if (tokenEnded(accessor)) {
                        log.warn("Reject STOMP SUBSCRIBE: token revoked or expired, sessionId={}",
                                accessor.getSessionId());
                        throw new org.springframework.messaging.MessageDeliveryException(
                                "Token revoked or expired");
                    }
                    String dest = accessor.getDestination();
                    java.security.Principal user = accessor.getUser();
                    if (!(user instanceof org.springframework.security.core.Authentication authentication)
                            || !authentication.isAuthenticated() || dest == null || !isDestinationAllowed(dest, user)) {
                        log.warn("Reject STOMP SUBSCRIBE: user={} dest={}",
                                user == null ? "anon" : user.getName(), dest);
                        throw new org.springframework.messaging.MessageDeliveryException(
                                "Subscription not permitted: " + dest);
                    }
                }
                return message;
            }
        });
    }

    /** 会话所用令牌已过期或已被吊销；吊销存储不可用时按已失效处理（fail-closed）。 */
    private boolean tokenEnded(StompHeaderAccessor accessor) {
        if (sessionRegistry.expired(accessor.getSessionId())) {
            return true;
        }
        Object jti = accessor.getSessionAttributes() == null ? null : accessor.getSessionAttributes().get(JTI_ATTRIBUTE);
        if (!(jti instanceof String value)) {
            return true;
        }
        try {
            return revocationService.isRevoked(value) || sessionRegistry.revokedForUser(accessor.getSessionId());
        } catch (com.crypto.api.security.RevocationStoreUnavailableException unavailable) {
            return true;
        }
    }

    /** 实时订阅按公共、租户、用户和管理员范围校验。 */
    private boolean isDestinationAllowed(String dest, java.security.Principal user) {
        if (dest.startsWith("/topic/tenant/")) {
            return isTenantDestinationAllowed(dest, user);
        }
        if (dest.startsWith("/topic/admin/")) {
            return user instanceof org.springframework.security.core.Authentication a
                    && a.getAuthorities().stream().anyMatch(g -> "ROLE_ADMIN".equals(g.getAuthority()));
        }
        if (dest.startsWith("/user/")) {
            return user != null && dest.equals("/user/queue/notifications");
        }
        if (dest.startsWith("/topic/")) {
            return topicMatches(dest, "/topic/alerts")
                    || topicMatches(dest, "/topic/alert-brief")
                    || topicMatches(dest, "/topic/price")
                    || topicMatches(dest, "/topic/market")
                    || topicMatches(dest, "/topic/arbitrage")
                    || topicMatches(dest, "/topic/dq")
                    || topicMatches(dest, "/topic/dq-quarantine")
                    || topicMatches(dest, "/topic/notification")
                    || topicMatches(dest, "/topic/heartbeat")
                    // /topic/system：系统级广播（WebSocketPushService 推送），此前 ACL 漏配
                    // 导致客户端订阅被拒 → STOMP ERROR 帧拆毁整条实时连接。
                    || topicMatches(dest, "/topic/system")
                    || dest.startsWith("/topic/public/");
        }
        return false;
    }

    private boolean isTenantDestinationAllowed(String destination, java.security.Principal user) {
        String[] segments = destination.split("/");
        if (segments.length < 5 || !"topic".equals(segments[1]) || !"tenant".equals(segments[2])) {
            return false;
        }
        long destinationTenant;
        try {
            destinationTenant = Long.parseLong(segments[3]);
        } catch (NumberFormatException ex) {
            return false;
        }
        if (!(user instanceof org.springframework.security.core.Authentication authentication)
                || !(authentication.getDetails() instanceof AuthContext context)) {
            return false;
        }
        if (context.getTenantId() == null || context.getTenantId() != destinationTenant) {
            return false;
        }
        int suffixStart = 4;
        if ("user".equals(segments[4])) {
            if (segments.length < 7 || context.getUserId() == null
                    || !context.getUserId().toString().equals(segments[5])) {
                return false;
            }
            suffixStart = 6;
        }
        String suffix = String.join("/", java.util.Arrays.copyOfRange(segments, suffixStart, segments.length));
        return topicMatches("/topic/" + suffix, "/topic/alerts")
                || topicMatches("/topic/" + suffix, "/topic/alert-brief")
                || topicMatches("/topic/" + suffix, "/topic/arbitrage");
    }

    private boolean topicMatches(String destination, String topic) {
        return destination.equals(topic) || destination.startsWith(topic + "/");
    }
}
