package com.crypto.api.websocket;

import com.alibaba.druid.spring.boot4.autoconfigure.DruidDataSourceAutoConfigure;
import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.security.SecurityConfigProperties;
import com.crypto.api.config.WebSocketConfig;
import com.crypto.api.dto.auth.AuthUserProfile;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.security.JwtTokenProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import com.crypto.api.entity.User;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.security.JwtAccessAuthentication;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisRepositoriesAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.springframework.web.socket.sockjs.client.SockJsClient;
import org.springframework.web.socket.sockjs.client.Transport;
import org.springframework.web.socket.sockjs.client.WebSocketTransport;

import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.crypto.api.security.JwtRevocationService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = WebSocketAuthIntegrationTest.TestApplication.class)
@TestPropertySource(properties = {
        "security-config.jwt.secret=0123456789abcdef0123456789abcdef0123456789abcdef",
        "websocket.allowed-origins=*",
        "spring.main.banner-mode=off"
})
class WebSocketAuthIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private WebSocketPushService webSocketPushService;

    @MockitoBean
    private JwtRevocationService jwtRevocationService;

    @MockitoBean
    private UserMapper users;

    @MockitoBean
    private RoleMapper roles;

    @Autowired
    private WebSocketSessionRegistry sessionRegistry;

    @Autowired
    private org.springframework.context.ApplicationEventPublisher events;

    @BeforeEach
    void activeAccount() {
        setTenant(1L);
    }

    private void setTenant(long tenantId) {
        when(users.selectById(1L)).thenReturn(User.builder()
                .id(1L).username("ws-user").tenantId(tenantId).status(1).build());
    }

    private WebSocketStompClient stompClient;

    @AfterEach
    void tearDown() {
        if (stompClient != null) {
            stompClient.stop();
        }
    }

    @Test
    void shouldConnectThroughRealSockJsEndpointAndReceivePriceUpdate() throws Exception {
        TestSessionHandler sessionHandler = new TestSessionHandler();
        StompSession session = connect(buildAccessToken(), sessionHandler);
        BlockingQueue<Map<?, ?>> payloads = new LinkedBlockingQueue<>();

        session.subscribe("/topic/price/BTC-USDT", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return Map.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                if (payload instanceof Map<?, ?> map) {
                    payloads.offer(map);
                }
            }
        });

        Thread.sleep(150L);
        webSocketPushService.pushPriceUpdate("BTC-USDT", Map.of(
                "symbol", "BTC-USDT",
                "price", 65000.25d,
                "source", "integration-test"));

        Map<?, ?> payload = payloads.poll(5, TimeUnit.SECONDS);
        Assertions.assertNotNull(payload, "Did not receive websocket payload");
        Assertions.assertEquals("BTC-USDT", payload.get("symbol"));
        Assertions.assertEquals(65000.25d, ((Number) payload.get("price")).doubleValue(), 0.00001d);
        Assertions.assertEquals("integration-test", payload.get("source"));
        Assertions.assertFalse(sessionHandler.transportErrorFuture.isDone(), "Unexpected websocket transport error");

        session.disconnect();
    }

    @Test
    void shouldRejectStompConnectWithoutAuthorizationHeader() {
        TestSessionHandler sessionHandler = new TestSessionHandler();

        ExecutionException executionException = Assertions.assertThrows(ExecutionException.class,
                () -> connect(null, sessionHandler));

        Assertions.assertTrue(
                sessionHandler.protocolErrorFuture.isDone()
                        || sessionHandler.transportErrorFuture.isDone()
                        || executionException.getCause() != null,
                "Expected websocket authentication failure to surface");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/topic/tenant/1/user/2/alerts", "/topic/tenant/1/user/2/alert-brief",
            "/topic/tenant/2/user/1/alerts"})
    void shouldRejectCrossUserOrCrossTenantSubscriptions(String destination) throws Exception {
        TestSessionHandler handler = new TestSessionHandler();
        StompSession session = connect(buildAccessToken(), handler);
        session.subscribe(destination, handler);
        Assertions.assertNotNull(handler.protocolErrorFuture.get(5, TimeUnit.SECONDS));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/topic/market", "/topic/market/BTC-USDT", "/topic/dq", "/topic/notification",
            "/topic/heartbeat"})
    void shouldRejectTopicsNothingPublishesTo(String destination) throws Exception {
        // FR-33：这些主题在白名单里，但 WebSocketPushService 从不向它们发送；订阅者永远收不到数据
        TestSessionHandler handler = new TestSessionHandler();
        StompSession session = connect(buildAccessToken(), handler);
        session.subscribe(destination, handler);
        Assertions.assertNotNull(handler.protocolErrorFuture.get(5, TimeUnit.SECONDS));
    }

    @Test
    void shouldRejectClientInjectionIntoBrokerTopics() throws Exception {
        TestSessionHandler handler = new TestSessionHandler();
        StompSession session = connect(buildAccessToken(), handler);
        session.send("/topic/tenant/2/alerts", Map.of("message", "forged"));
        try {
            Assertions.assertNotNull(handler.protocolErrorFuture.get(5, TimeUnit.SECONDS));
        } catch (TimeoutException timeout) {
            Assertions.fail("Rejected SEND did not produce a STOMP ERROR; connected=" + session.isConnected()
                    + ", transportFailureObserved=" + handler.transportErrorFuture.isDone(), timeout);
        }
    }

    @Test
    void shouldDeliverPrivateBriefToItsAuthenticatedOwner() throws Exception {
        TestSessionHandler handler = new TestSessionHandler();
        StompSession session = connect(buildAccessToken(), handler);
        BlockingQueue<Map<?, ?>> payloads = new LinkedBlockingQueue<>();
        session.subscribe("/topic/tenant/1/user/1/alert-brief", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return Map.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                payloads.offer((Map<?, ?>) payload);
            }
        });
        Map<?, ?> received = null;
        // 等待 broker 安装订阅，不依赖单次固定延迟判断异步协议是否完成。
        for (int attempt = 0; attempt < 20 && received == null; attempt++) {
            webSocketPushService.pushAlertBrief(1L, 1L, Map.of("alertId", "private-brief"));
            received = payloads.poll(100, TimeUnit.MILLISECONDS);
        }
        Assertions.assertNotNull(received);
        Assertions.assertEquals("private-brief", received.get("alertId"));
        session.disconnect();
    }

    @Test
    void shouldRejectStompConnectForRevokedAccessToken() {
        when(jwtRevocationService.isRevoked(anyString())).thenReturn(true);
        TestSessionHandler sessionHandler = new TestSessionHandler();

        ExecutionException executionException = Assertions.assertThrows(ExecutionException.class,
                () -> connect(buildAccessToken(), sessionHandler));

        Assertions.assertTrue(
                sessionHandler.protocolErrorFuture.isDone()
                        || sessionHandler.transportErrorFuture.isDone()
                        || executionException.getCause() != null,
                "Expected revoked websocket token to be rejected");
    }

    @Test
    void shouldRejectSubscribeOnceTheTokenWasRevokedAfterConnect() throws Exception {
        // N-06：CONNECT 时令牌有效，之后登出（吊销）；此前只在 CONNECT 检查，订阅照样成功
        TestSessionHandler handler = new TestSessionHandler();
        StompSession session = connect(buildAccessToken(), handler);
        when(jwtRevocationService.isRevoked(anyString())).thenReturn(true);

        session.subscribe("/topic/price/BTC-USDT", handler);

        Assertions.assertNotNull(handler.protocolErrorFuture.get(5, TimeUnit.SECONDS));
    }

    @Test
    void shouldDisconnectSessionsOfARevokedTokenAtOnce() throws Exception {
        // N-06：登出后服务端推送不经过入站通道，必须主动断开该令牌的会话
        String token = buildAccessToken();
        TestSessionHandler handler = new TestSessionHandler();
        connect(token, handler);

        events.publishEvent(new com.crypto.api.security.TokenRevokedEvent(jwtTokenProvider.getJti(token)));

        Assertions.assertNotNull(handler.transportErrorFuture.get(5, TimeUnit.SECONDS),
                "the session of a revoked token must be closed by the server");
    }

    @Test
    void tenantChangeClosesExistingSessionAndReconnectUsesCurrentTenant() throws Exception {
        String token = buildAccessToken();
        TestSessionHandler original = new TestSessionHandler();
        connect(token, original);

        setTenant(2L);
        sessionRegistry.sweep();
        Assertions.assertNotNull(original.transportErrorFuture.get(5, TimeUnit.SECONDS));
        stompClient.stop();

        TestSessionHandler reconnected = new TestSessionHandler();
        StompSession session = connect(token, reconnected);
        session.subscribe("/topic/tenant/1/alerts", reconnected);
        Assertions.assertNotNull(reconnected.protocolErrorFuture.get(5, TimeUnit.SECONDS));
    }

    @Test
    void notificationQueueUsesCurrentTenantEvenWhenUsernameAndTokenStayTheSame() throws Exception {
        String token = buildAccessToken();
        setTenant(2L);
        StompSession session = connect(token, new TestSessionHandler());
        CompletableFuture<Void> currentTenantMessage = new CompletableFuture<>();
        CompletableFuture<Void> previousTenantMessage = new CompletableFuture<>();
        session.subscribe("/user/queue/notifications", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return Map.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                Object message = ((Map<?, ?>) payload).get("message");
                if ("current-tenant".equals(message)) {
                    currentTenantMessage.complete(null);
                } else if ("previous-tenant".equals(message)) {
                    previousTenantMessage.complete(null);
                }
            }
        });

        for (int attempt = 0; attempt < 20 && !currentTenantMessage.isDone(); attempt++) {
            webSocketPushService.pushToUser(1L, 1L, Map.of("message", "previous-tenant"));
            webSocketPushService.pushToUser(2L, 1L, Map.of("message", "current-tenant"));
            try {
                currentTenantMessage.get(100, TimeUnit.MILLISECONDS);
            } catch (TimeoutException waitingForSubscription) {
                // 等待 broker 完成订阅，再同时验证两个租户的发送结果。
            }
        }
        Assertions.assertTrue(currentTenantMessage.isDone(), "当前租户的合法通知应送达");
        Assertions.assertThrows(TimeoutException.class, () -> previousTenantMessage.get(300, TimeUnit.MILLISECONDS));
        session.disconnect();
    }

    private StompSession connect(String token, TestSessionHandler sessionHandler) throws Exception {
        stompClient = new WebSocketStompClient(new SockJsClient(List.of(
                websocketTransport())));
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());
        stompClient.setDefaultHeartbeat(new long[] {0L, 0L});

        StompHeaders connectHeaders = new StompHeaders();
        if (token != null) {
            connectHeaders.add("Authorization", "Bearer " + token);
        }

        return stompClient.connectAsync(
                        "http://127.0.0.1:" + port + "/ws",
                        new WebSocketHttpHeaders(),
                        connectHeaders,
                        sessionHandler)
                .get(5, TimeUnit.SECONDS);
    }

    private Transport websocketTransport() {
        return new WebSocketTransport(new StandardWebSocketClient());
    }

    private String buildAccessToken() {
        return jwtTokenProvider.createAccessToken(AuthUserProfile.builder()
                .userId(1L)
                .tenantId(1L)
                .username("ws-user")
                .roles(List.of("USER"))
                .build());
    }

    private static final class TestSessionHandler extends StompSessionHandlerAdapter {
        private final CompletableFuture<Throwable> transportErrorFuture = new CompletableFuture<>();
        private final CompletableFuture<Throwable> protocolErrorFuture = new CompletableFuture<>();

        @Override
        public void handleException(StompSession session, StompCommand command, StompHeaders headers,
                                    byte[] payload, Throwable exception) {
            protocolErrorFuture.complete(exception);
        }

        @Override
        public void handleTransportError(StompSession session, Throwable exception) {
            transportErrorFuture.complete(exception);
        }

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return String.class;
        }

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            protocolErrorFuture.complete(new IllegalStateException(String.valueOf(payload)));
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            DataSourceTransactionManagerAutoConfiguration.class,
            DataRedisAutoConfiguration.class,
            DataRedisRepositoriesAutoConfiguration.class,
            KafkaAutoConfiguration.class,
            MybatisPlusAutoConfiguration.class,
            DruidDataSourceAutoConfigure.class
    })
    @EnableConfigurationProperties(SecurityConfigProperties.class)
    @Import({
            SecurityConfig.class,
            WebSocketConfig.class,
            WebSocketPushService.class,
            JwtTokenProvider.class,
            JwtAccessAuthentication.class,
            JwtAuthenticationFilter.class
    })
    static class TestApplication {
    }
}
