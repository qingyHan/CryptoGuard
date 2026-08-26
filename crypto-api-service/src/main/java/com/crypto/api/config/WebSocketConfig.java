package com.crypto.api.config;

import com.crypto.api.security.JwtTokenProvider;
import com.crypto.api.security.JwtRevocationService;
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
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final String DEFAULT_ORIGINS = "http://localhost:5173,http://localhost:3000,http://localhost:80";

    @Value("${websocket.allowed-origins:" + DEFAULT_ORIGINS + "}")
    private String allowedOrigins;

    private final JwtTokenProvider jwtTokenProvider;
    private final JwtRevocationService revocationService;

    public WebSocketConfig(JwtTokenProvider jwtTokenProvider, JwtRevocationService revocationService) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.revocationService = revocationService;
    }

    /**
     * 启动时检查 CORS 配置是否仍在使用默认开发域名
     */
    @PostConstruct
    void validateCorsOrigins() {
        if (DEFAULT_ORIGINS.equals(allowedOrigins)) {
            log.warn("⚠ WebSocket 允许来源仍为默认开发域名 ({}). 生产环境请通过 CORS_ALLOWED_ORIGINS 环境变量配置真实域名！", allowedOrigins);
        }
        if (allowedOrigins.contains("*")) {
            log.warn("⚠ WebSocket 允许来源包含通配符 '*', 存在安全风险！请限制为具体域名。");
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
                                && !revocationService.isRevoked(jwtTokenProvider.getJti(token))) {
                            String username = jwtTokenProvider.getUsername(token);
                            List<String> roles = jwtTokenProvider.getRoles(token);
                            List<SimpleGrantedAuthority> authorities = roles.stream()
                                    .map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                                    .toList();

                            UsernamePasswordAuthenticationToken auth =
                                    new UsernamePasswordAuthenticationToken(username, null, authorities);
                            accessor.setUser(auth);
                            log.debug("WebSocket STOMP CONNECT 鉴权成功: user={}", username);
                        } else {
                            log.warn("WebSocket STOMP CONNECT 鉴权失败: invalid JWT token");
                            throw new org.springframework.messaging.MessageDeliveryException("Invalid JWT token");
                        }
                    } else {
                        // No Authorization header — reject CONNECT to prevent unauthorised subscriptions.
                        // If read-only public topics are needed in the future, add explicit topic-level
                        // allow-listing here rather than accepting all anonymous connections globally.
                        log.warn("WebSocket STOMP CONNECT \u62d2\u7edd\u5339\u540d\u8fde\u63a5: \u65e0 Authorization \u5934");
                        throw new org.springframework.messaging.MessageDeliveryException(
                                "WebSocket connection requires JWT authentication");
                    }
                }
                // [H-A5] SUBSCRIBE destination ACL
                if (accessor != null && StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
                    String dest = accessor.getDestination();
                    java.security.Principal user = accessor.getUser();
                    if (dest != null && !isDestinationAllowed(dest, user)) {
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

    /** [H-A5] STOMP destination ACL\uff1badmin \u4ec5 ROLE_ADMIN\uff0c\u5176\u4ed6\u4e1a\u52a1 topic \u653e\u884c\u5df2\u8ba4\u8bc1\u7528\u6237\u3002 */
    private boolean isDestinationAllowed(String dest, java.security.Principal user) {
        if (dest.startsWith("/topic/admin/")) {
            return user instanceof org.springframework.security.core.Authentication a
                    && a.getAuthorities().stream().anyMatch(g -> "ROLE_ADMIN".equals(g.getAuthority()));
        }
        if (dest.startsWith("/user/")) {
            return user != null;
        }
        if (dest.startsWith("/topic/")) {
            return dest.startsWith("/topic/alerts")
                    || dest.startsWith("/topic/alert-brief")
                    || dest.startsWith("/topic/price")
                    || dest.startsWith("/topic/market")
                    || dest.startsWith("/topic/arbitrage")
                    || dest.startsWith("/topic/dq")
                    || dest.startsWith("/topic/notification")
                    // /topic/system：系统级广播（WebSocketPushService 推送），此前 ACL 漏配
                    // 导致客户端订阅被拒 → STOMP ERROR 帧拆毁整条实时连接。
                    || dest.startsWith("/topic/system")
                    || dest.startsWith("/topic/public/");
        }
        return false;
    }
}
