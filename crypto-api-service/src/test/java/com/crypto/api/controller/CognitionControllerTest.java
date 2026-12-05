package com.crypto.api.controller;

import com.crypto.api.config.GlobalExceptionHandler;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.cognition.DqDiagnoseRequest;
import com.crypto.api.dto.cognition.DqDiagnoseResponse;
import com.crypto.api.dto.cognition.WhyAnalysisView;
import com.crypto.cognition.diagnostics.CognitionDiagnosisException;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.KpiEventService;
import com.crypto.api.service.CognitionKpiQueryService;
import com.crypto.api.service.DqDiagnosisService;
import com.crypto.api.service.kpi.AgentExperienceKpiQuery;
import com.crypto.api.service.kpi.DecisionQualityKpiQuery;
import com.crypto.api.service.kpi.FeedbackKpiQuery;
import com.crypto.api.service.kpi.PaperTradingKpiQuery;
import com.crypto.api.service.support.PaperTradingPersistenceService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.logging.CognitionKpiResponse;
import com.crypto.cognition.logging.DecisionQualitySourceKpi;
import com.crypto.cognition.logging.FeedbackLogger;
import com.crypto.cognition.logging.FeedbackRequest;
import com.crypto.cognition.logging.FeedbackEvent;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.cognition.why.WhyEngineService;
import com.crypto.cognition.why.model.WhyResponse;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.CallableProcessingInterceptor;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import com.crypto.api.security.AuthContext;
import com.crypto.cognition.logging.DecisionPrincipal;
import com.crypto.api.cognition.outbound.CognitionPyClient;
import com.crypto.api.cognition.outbound.CognitionStreamResponse;
import com.crypto.cognition.cep.CepRuleCompiler;
import com.crypto.cognition.cep.CepRuleDryRunService;
import com.crypto.cognition.sandbox.CounterfactualReplayService;
import com.crypto.cognition.sandbox.ReplayShareService;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;

import com.crypto.cognition.ops.OpsCopilotService;
import com.crypto.cognition.ops.FlinkScalingAdvisor;
import com.crypto.cognition.report.MonthlyReviewService;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.crypto.api.testsupport.MockitoGenericSupport.anyResultSetExtractor;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * CognitionController 单元测试类。
 */
class CognitionControllerTest {

    private WhyEngineService whyEngineService;
    private AlertService alertService;
    private ObjectMapper objectMapper;
    private FeedbackLogger feedbackLogger;
    private JdbcTemplate clickHouseJdbcTemplate;
    private PaperTradingPersistenceService paperTradingPersistenceService;
    private KpiEventService kpiEventService;
    private CognitionPyClient cognitionPyClient;
    private CepRuleCompiler cepRuleCompiler;
    private CepRuleDryRunService cepRuleDryRunService;
    private CounterfactualReplayService counterfactualReplayService;
    private ReplayShareService replayShareService;
    private CognitionSidecarGateway cognitionSidecarGateway;

    private OpsCopilotService opsCopilotService;
    private FlinkScalingAdvisor flinkScalingAdvisor;
    private MonthlyReviewService monthlyReviewService;

    private CognitionController controller;

    @BeforeEach
    void setUp() {
        whyEngineService = mock(WhyEngineService.class);
        alertService = mock(AlertService.class);
        feedbackLogger = mock(FeedbackLogger.class);
        clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        paperTradingPersistenceService = mock(PaperTradingPersistenceService.class);
        kpiEventService = mock(KpiEventService.class);
        cognitionPyClient = mock(CognitionPyClient.class);
        cepRuleCompiler = mock(CepRuleCompiler.class);
        cepRuleDryRunService = mock(CepRuleDryRunService.class);
        counterfactualReplayService = mock(CounterfactualReplayService.class);
        replayShareService = mock(ReplayShareService.class);
        cognitionSidecarGateway = mock(CognitionSidecarGateway.class);

        opsCopilotService = mock(OpsCopilotService.class);
        flinkScalingAdvisor = mock(FlinkScalingAdvisor.class);
        monthlyReviewService = mock(MonthlyReviewService.class);

        AuthContext authContext = AuthContext.builder()
                .userId(1001L)
                .tenantId(1L)
                .username("cognition-test-user")
                .roles(List.of("ROLE_USER"))
                .build();
        var authentication = new UsernamePasswordAuthenticationToken(
                authContext.getUsername(), null, List.of());
        authentication.setDetails(authContext);
        SecurityContextHolder.getContext().setAuthentication(authentication);

        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        controller = new CognitionController(
                whyEngineService,
                alertService,
                objectMapper,
                feedbackLogger,
                new CognitionKpiQueryService(
                        new FeedbackKpiQuery(clickHouseJdbcTemplate),
                        new AgentExperienceKpiQuery(clickHouseJdbcTemplate),
                        new DecisionQualityKpiQuery(clickHouseJdbcTemplate),
                        new PaperTradingKpiQuery(clickHouseJdbcTemplate),
                        paperTradingPersistenceService),
                kpiEventService,
                cognitionPyClient,
                cepRuleCompiler,
                cepRuleDryRunService,
                counterfactualReplayService,
                replayShareService,
                new DqDiagnosisService(
                        cognitionSidecarGateway,
                        mock(CognitionSidecarOutcomeRecorder.class)),
                opsCopilotService,
                flinkScalingAdvisor,
                monthlyReviewService,
                new com.crypto.api.service.CognitionStreamAdmissionGuard(2)
        );
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void chatShouldForwardStableRequestIdToPythonSidecar() throws Exception {
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setSessionId("session-request-1");
        request.setSymbol("ETH-USDT");
        request.setMessage("请诊断当前行情");
        request.setRequestId("request-0001");
        when(cognitionPyClient.post(eq("/api/cognition/agent/chat"), any()))
                .thenReturn(objectMapper.readTree("{\"sessionId\":\"session-request-1\",\"answer\":\"ok\"}"));

        var response = controller.runChatSession(request);

        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(200, response.getBody().getCode());
        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        verify(cognitionPyClient).post(eq("/api/cognition/agent/chat"), payloadCaptor.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) payloadCaptor.getValue();
        assertEquals("request-0001", payload.get("requestId"));
        assertEquals(1001L, payload.get("userId"));
        verify(kpiEventService).recordEvent(
                eq("agent_chat_response"), eq("request-0001"), eq("ETH-USDT"),
                eq(null), anyLong(), anyMap(), eq(1L));
        assertEquals("ETH-USDT", payload.get("symbol"));
    }

    @Test
    void chatForwardsTheStructuredContextAndLeavesItOutWhenThereIsNone() throws Exception {
        // FR-02：此前只转发 message/symbol，侧车不知道是哪条预警、哪些证据节点
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setSessionId("session-context-1");
        request.setSymbol("SOL-USDT");
        request.setMessage("这条预警为什么触发");
        request.setRequestId("request-context-1");
        request.setKind("ALERT");
        request.setAlertId("alert-1792480646268-22514184");
        request.setEvidenceNodeIds(List.of("kline-SOL-USDT-15", "trades-SOL-15"));
        when(cognitionPyClient.post(eq("/api/cognition/agent/chat"), any()))
                .thenReturn(objectMapper.readTree("{\"sessionId\":\"session-context-1\",\"answer\":\"ok\"}"));

        controller.runChatSession(request);
        request.setKind(null);
        request.setAlertId(null);
        request.setEvidenceNodeIds(null);
        controller.runChatSession(request);

        ArgumentCaptor<Object> payloads = ArgumentCaptor.forClass(Object.class);
        verify(cognitionPyClient, times(2)).post(eq("/api/cognition/agent/chat"), payloads.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> withContext = (Map<String, Object>) payloads.getAllValues().get(0);
        assertEquals(Map.of("kind", "ALERT", "alertId", "alert-1792480646268-22514184",
                "evidenceNodeIds", List.of("kline-SOL-USDT-15", "trades-SOL-15")), withContext.get("context"));
        @SuppressWarnings("unchecked")
        Map<String, Object> plain = (Map<String, Object>) payloads.getAllValues().get(1);
        assertFalse(plain.containsKey("context"));
    }

    @Test
    void chatContextIsValidatedBeforeAnythingIsSent() {
        jakarta.validation.Validator validator = jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator();
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setSessionId("session-context-2");
        request.setMessage("q");
        request.setRequestId("request-context-2");
        assertTrue(validator.validate(request).isEmpty());

        request.setKind("SOMETHING");
        request.setAlertId("../etc");
        request.setEvidenceNodeIds(java.util.stream.IntStream.range(0, 21).mapToObj(i -> "n-" + i).toList());
        assertEquals(java.util.Set.of("kind", "alertId", "evidenceNodeIds"), validator.validate(request).stream()
                .map(violation -> violation.getPropertyPath().toString())
                .collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void chatShouldAttachSignedPrincipalContextWhenConfigured() throws Exception {
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setSessionId("session-signed-1");
        request.setSymbol("BTC-USDT");
        request.setMessage("读取当前证据");
        request.setRequestId("request-signed-1");
        when(cognitionPyClient.isPrincipalSigningConfigured()).thenReturn(true);
        when(cognitionPyClient.post(
                eq("/api/cognition/agent/chat"), any(), any(CognitionPyClient.PrincipalContext.class)))
                .thenReturn(objectMapper.readTree("{\"sessionId\":\"session-signed-1\",\"answer\":\"ok\"}"));

        var response = controller.runChatSession(request);

        assertEquals(200, response.getStatusCode().value());
        ArgumentCaptor<CognitionPyClient.PrincipalContext> contextCaptor =
                ArgumentCaptor.forClass(CognitionPyClient.PrincipalContext.class);
        verify(cognitionPyClient).post(
                eq("/api/cognition/agent/chat"), any(), contextCaptor.capture());
        CognitionPyClient.PrincipalContext context = contextCaptor.getValue();
        assertEquals("request-signed-1", context.requestId());
        assertEquals("USER", context.principalType());
        assertEquals(1001L, context.userId());
        assertEquals(1L, context.tenantId());
        assertEquals("agent.chat", context.scope().wireValue());
        assertTrue(context.expiresAt() > context.issuedAt());
        verify(cognitionPyClient, never()).post(eq("/api/cognition/agent/chat"), any());
    }

    @Test
    void persistedChatShouldRejectMissingRequestIdBeforeCallingSidecar() {
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setMessage("请诊断当前行情");

        var chatResponse = controller.runChatSession(request);
        var streamResponse = streamChat(request);

        assertEquals(400, chatResponse.getStatusCode().value());
        assertNotNull(chatResponse.getBody());
        assertEquals(400, chatResponse.getBody().getCode());
        assertEquals(400, streamResponse.getStatusCode().value());
        verifyNoInteractions(cognitionPyClient);
    }

    @Test
    void chatShouldPreserveSidecarRunningTurnConflict() {
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setSessionId("session-running");
        request.setMessage("重复请求");
        request.setRequestId("request-running");
        when(cognitionPyClient.post(eq("/api/cognition/agent/chat"), any()))
                .thenThrow(new CognitionPyClient.CognitionPyException(
                        "chat", 409, "chat_turn_in_progress", null));

        var response = controller.runChatSession(request);

        assertEquals(409, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(409, response.getBody().getCode());
        assertEquals("chat_turn_in_progress", response.getBody().getMessage());
        assertNull(response.getBody().getData());
    }

    @Test
    void exhaustedChatWaitHintShouldReturnCanonicalTimeoutWithoutSidecarCall() {
        var request = new CognitionController.ChatRequest();
        request.setSessionId("session-timeout");
        request.setMessage("请诊断当前行情");
        request.setRequestId("request-timeout");
        request.setMaxWaitMs(15_000L);

        var chat = controller.runChatSession(request);
        var stream = streamChat(request);

        assertEquals(504, chat.getStatusCode().value());
        assertEquals(CognitionRequestBudget.DEADLINE_EXCEEDED_CODE, chat.getBody().getMessage());
        assertEquals(504, stream.getStatusCode().value());
        assertEquals(CognitionRequestBudget.DEADLINE_EXCEEDED_CODE,
                stream.getHeaders().getFirst("X-Cognition-Error"));
        assertNull(stream.getBody());
        verifyNoInteractions(cognitionPyClient);
    }

    @Test
    void chatRoutesShouldBindHintMinusCleanupAndTransportReserve() {
        var request = new CognitionController.ChatRequest();
        request.setSessionId("session-budget");
        request.setMessage("请诊断当前行情");
        request.setRequestId("request-budget");
        request.setMaxWaitMs(20_000L);
        when(cognitionPyClient.post(eq("/api/cognition/agent/chat"), any()))
                .thenAnswer(invocation -> {
                    assertChatBudgetAndIdentity(invocation.getArgument(1));
                    return objectMapper.createObjectNode();
                });
        when(cognitionPyClient.postStream(eq("/api/cognition/agent/chat/stream"), any()))
                .thenAnswer(invocation -> {
                    assertChatBudgetAndIdentity(invocation.getArgument(1));
                    throw new CognitionPyClient.CognitionPyException(
                            "stream", 504, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE, null);
                });

        assertEquals(200, controller.runChatSession(request).getStatusCode().value());
        assertEquals(504, streamChat(request).getStatusCode().value());
        assertNull(CognitionRequestBudget.current());
    }

    private static void assertChatBudgetAndIdentity(Map<String, Object> payload) {
        var budget = CognitionRequestBudget.current();
        assertNotNull(budget);
        long workMs = Long.parseLong(budget.wireValue()) - System.currentTimeMillis();
        assertTrue(workMs > 0 && workMs <= 5_000);
        assertEquals("session-budget", payload.get("sessionId"));
        assertEquals("request-budget", payload.get("requestId"));
        assertEquals(1001L, payload.get("userId"));
        assertFalse(payload.containsKey("maxWaitMs"));
    }

    @Test
    void deleteSessionShouldPreserveSidecarRunningTurnConflict() {
        when(cognitionPyClient.delete(anyString()))
                .thenThrow(new CognitionPyClient.CognitionPyException(
                        "delete", 409, "chat_session_has_running_turn", null));

        var response = controller.deleteSession("session-running");

        assertEquals(409, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(409, response.getBody().getCode());
        assertNull(response.getBody().getData());
    }

    @Test
    void sessionHistoryAndDeleteMustRejectIdsOutsideChatContract() {
        assertThrows(com.crypto.api.exception.BusinessException.class,
                () -> controller.getSessionMessages("short"));
        assertThrows(com.crypto.api.exception.BusinessException.class,
                () -> controller.deleteSession("x".repeat(65)));

        verifyNoInteractions(cognitionPyClient);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            application/json | true
            text/plain, application/*;q=0.5 | true
            text/plain | false
            application/*;q=0.5, application/json;q=0 | false
            invalid-media-type | false
            """)
    void streamChatShouldRejectIncompatibleAcceptBeforeCallingSidecar(String accept, boolean jsonAllowed)
            throws Exception {
        var response = cognitionHttp().perform(post("/api/cognition/chat/stream")
                        .header(HttpHeaders.ACCEPT, accept)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"session-media-test","requestId":"request-media-test","message":"研判"}
                                """))
                .andExpect(status().isNotAcceptable())
                .andExpect(header().string(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE))
                .andExpect(header().string(HttpHeaders.VARY, HttpHeaders.ACCEPT));
        if (jsonAllowed) {
            response.andExpect(content().contentType(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.code").value(406))
                    .andExpect(jsonPath("$.message").isNotEmpty())
                    .andExpect(jsonPath("$.timestamp").exists());
        } else {
            response.andExpect(content().string(""));
        }
        verifyNoInteractions(cognitionPyClient);
    }

    private MockMvc cognitionHttp() {
        return MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new CognitionStreamResponse.CleanupInterceptor())
                .build();
    }

    private ResponseEntity<StreamingResponseBody> streamChat(CognitionController.ChatRequest request) {
        return controller.streamChatSession(request, new MockHttpServletRequest(), new MockHttpServletResponse());
    }

    @Test
    void streamChatShouldFlushBeforeCompletionAndForwardRequestId() throws Exception {
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setSessionId("session-stream-1");
        request.setMessage("请诊断当前行情");
        request.setRequestId("request-stream-1");
        @SuppressWarnings("unchecked")
        HttpResponse<java.io.InputStream> upstream = mock(HttpResponse.class);
        var upstreamBytes = "event: done\ndata: {\"sequence\":1}\n\n".getBytes(StandardCharsets.UTF_8);
        when(upstream.body()).thenReturn(new ByteArrayInputStream(upstreamBytes));
        var flushed = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        doAnswer(invocation -> {
            java.io.InputStream input = invocation.getArgument(0);
            java.io.OutputStream output = invocation.getArgument(1);
            java.io.Flushable downstream = invocation.getArgument(2);
            input.transferTo(output);
            downstream.flush();
            flushed.countDown();
            assertTrue(finish.await(5, TimeUnit.SECONDS), "stream must complete after the flush assertion");
            return null;
        }).when(cognitionPyClient).transferStream(any(), any(), any());
        when(cognitionPyClient.postStream(eq("/api/cognition/agent/chat/stream"), any())).thenReturn(upstream);

        MockMvc mvc = cognitionHttp();
        MvcResult streaming;
        try {
            streaming = mvc.perform(post("/api/cognition/chat/stream")
                            .accept(MediaType.TEXT_EVENT_STREAM)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsBytes(request)))
                    .andExpect(request().asyncStarted())
                    .andReturn();
            assertTrue(flushed.await(5, TimeUnit.SECONDS));
            assertTrue(streaming.getResponse().isCommitted());
            assertFalse(WebAsyncUtils.getAsyncManager(streaming.getRequest()).hasConcurrentResult());
        } finally {
            finish.countDown();
        }
        mvc.perform(asyncDispatch(streaming))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().bytes(upstreamBytes));
        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        verify(cognitionPyClient).postStream(eq("/api/cognition/agent/chat/stream"), payloadCaptor.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) payloadCaptor.getValue();
        assertEquals("request-stream-1", payload.get("requestId"));
        assertEquals("BTC-USDT", payload.get("symbol"));
    }

    @Test
    void streamChatShouldFailBeforeHeadersWhenSidecarCannotOpenStream() throws Exception {
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setMessage("请诊断当前行情");
        request.setRequestId("request-stream-open-failure");
        when(cognitionPyClient.postStream(eq("/api/cognition/agent/chat/stream"), any()))
                .thenThrow(new CognitionPyClient.CognitionPyException("stream", 503, "unavailable", null));

        var response = streamChat(request);

        assertEquals(503, response.getStatusCode().value());
        assertNull(response.getBody());
    }

    @Test
    void streamChatShouldPreserveRecognizedDeadlineAndReleasePermit() {
        var request = new CognitionController.ChatRequest();
        request.setMessage("请诊断当前行情");
        request.setRequestId("request-stream-deadline");
        when(cognitionPyClient.postStream(eq("/api/cognition/agent/chat/stream"), any()))
                .thenThrow(new CognitionPyClient.CognitionPyException(
                        "stream", 504, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE, null))
                .thenThrow(new CognitionPyClient.CognitionPyException("stream", 504, "gateway_timeout", null))
                .thenThrow(new CognitionPyClient.CognitionPyException(
                        "stream", 504, CognitionRequestBudget.DEADLINE_EXCEEDED_CODE, null));

        var response = streamChat(request);
        assertEquals(504, response.getStatusCode().value());
        assertEquals(CognitionRequestBudget.DEADLINE_EXCEEDED_CODE,
                response.getHeaders().getFirst("X-Cognition-Error"));
        assertNull(response.getBody());
        assertEquals(503, streamChat(request).getStatusCode().value());
        assertEquals(504, streamChat(request).getStatusCode().value());
    }

    @Test
    void streamChatShouldPreserveSafeSidecarValidationStatus() throws Exception {
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setMessage("请诊断当前行情");
        request.setRequestId("request-stream-validation");
        when(cognitionPyClient.postStream(eq("/api/cognition/agent/chat/stream"), any()))
                .thenThrow(new CognitionPyClient.CognitionPyException("stream", 422, "invalid request", null));

        var response = streamChat(request);

        assertEquals(422, response.getStatusCode().value());
        assertNull(response.getBody());
    }

    @Test
    void streamChatShouldMapInternalSidecarAuthFailureToUnavailable() throws Exception {
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setMessage("请诊断当前行情");
        request.setRequestId("request-stream-internal-auth");
        when(cognitionPyClient.postStream(eq("/api/cognition/agent/chat/stream"), any()))
                .thenThrow(new CognitionPyClient.CognitionPyException(
                        "stream", 401, "invalid_internal_token", null));

        var response = streamChat(request);

        assertEquals(503, response.getStatusCode().value());
        assertEquals("invalid_internal_token", response.getHeaders().getFirst("X-Cognition-Error"));
        assertNull(response.getBody());
    }

    @Test
    void streamChatShouldPreserveConflictReasonAndRetryAfterHeader() throws Exception {
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setSessionId("session-stream-conflict");
        request.setMessage("重复请求");
        request.setRequestId("request-stream-conflict");
        when(cognitionPyClient.postStream(eq("/api/cognition/agent/chat/stream"), any()))
                .thenThrow(new CognitionPyClient.CognitionPyException(
                        "stream", 409, "chat_turn_in_progress", "17", null));

        var response = streamChat(request);

        assertEquals(409, response.getStatusCode().value());
        assertEquals("chat_turn_in_progress", response.getHeaders().getFirst("X-Cognition-Error"));
        assertEquals("17", response.getHeaders().getFirst("Retry-After"));
        assertNull(response.getBody());
    }

    @Test
    void streamChatShouldRejectExcessActiveStreamsAndReleaseAfterCompletion() throws Exception {
        var guard = new com.crypto.api.service.CognitionStreamAdmissionGuard(1);
        controller = new CognitionController(whyEngineService, alertService, objectMapper,
                feedbackLogger, new CognitionKpiQueryService(
                        new FeedbackKpiQuery(clickHouseJdbcTemplate),
                        new AgentExperienceKpiQuery(clickHouseJdbcTemplate),
                        new DecisionQualityKpiQuery(clickHouseJdbcTemplate),
                        new PaperTradingKpiQuery(clickHouseJdbcTemplate),
                        paperTradingPersistenceService),
                kpiEventService, cognitionPyClient, cepRuleCompiler, cepRuleDryRunService,
                counterfactualReplayService, replayShareService,
                new DqDiagnosisService(cognitionSidecarGateway, mock(CognitionSidecarOutcomeRecorder.class)),
                opsCopilotService, flinkScalingAdvisor, monthlyReviewService, guard);
        @SuppressWarnings("unchecked")
        HttpResponse<java.io.InputStream> upstream = mock(HttpResponse.class);
        when(upstream.body()).thenReturn(new ByteArrayInputStream("event: done\n\n".getBytes(StandardCharsets.UTF_8)));
        doAnswer(invocation -> {
            java.io.InputStream input = invocation.getArgument(0);
            java.io.OutputStream output = invocation.getArgument(1);
            java.io.Flushable downstream = invocation.getArgument(2);
            input.transferTo(output);
            downstream.flush();
            return null;
        }).when(cognitionPyClient).transferStream(any(), any(), any());
        when(cognitionPyClient.postStream(eq("/api/cognition/agent/chat/stream"), any())).thenReturn(upstream);
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setMessage("请诊断当前行情");
        request.setRequestId("request-admission-0001");

        var first = streamChat(request);
        var rejected = streamChat(request);
        assertEquals(429, rejected.getStatusCode().value());

        first.getBody().writeTo(new java.io.ByteArrayOutputStream());
        var admittedAfterRelease = streamChat(request);
        assertEquals(200, admittedAfterRelease.getStatusCode().value());
        admittedAfterRelease.getBody().writeTo(new java.io.ByteArrayOutputStream());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void abandonedMvcBodyMustCloseUpstreamAndReturnPermit(boolean asyncSupported) throws Exception {
        var closed = new AtomicInteger();
        @SuppressWarnings("unchecked")
        HttpResponse<java.io.InputStream> upstream = mock(HttpResponse.class);
        when(upstream.body()).thenAnswer(invocation -> new ByteArrayInputStream(new byte[0]) {
            @Override
            public void close() {
                closed.incrementAndGet();
            }
        });
        when(cognitionPyClient.postStream(eq("/api/cognition/agent/chat/stream"), any())).thenReturn(upstream);

        var mvc = cognitionHttp();
        var adapter = mvc.getDispatcherServlet().getWebApplicationContext().getBean(RequestMappingHandlerAdapter.class);
        adapter.setTaskExecutor(new TaskExecutorAdapter(task -> {
            throw new TaskRejectedException("Test stream executor is unavailable");
        }));
        var request = new CognitionController.ChatRequest();
        request.setSessionId("session-executor-test");
        request.setRequestId("request-stream-executor");
        request.setMessage("synthetic");

        // 超过单用户的两个名额，确保 Spring 结束每个未执行的请求后归还了名额。
        for (int attempt = 1; attempt <= 3; attempt++) {
            var result = mvc.perform(post("/api/cognition/chat/stream")
                            .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_JSON)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsBytes(request))
                            .with(servletRequest -> {
                                servletRequest.setAsyncSupported(asyncSupported);
                                return servletRequest;
                            }))
                    .andReturn();
            assertEquals(asyncSupported, result.getRequest().isAsyncStarted());
            if (asyncSupported) {
                var manager = WebAsyncUtils.getAsyncManager(result.getRequest());
                assertInstanceOf(TaskRejectedException.class, manager.getConcurrentResult());
                result.getRequest().getAsyncContext().complete();
            } else {
                assertInstanceOf(IllegalStateException.class, result.getResolvedException());
            }
            assertEquals(attempt, closed.get());
        }
        verify(cognitionPyClient, times(3)).postStream(eq("/api/cognition/agent/chat/stream"), any());
        verify(cognitionPyClient, never()).transferStream(any(), any(), any());
    }

    @Test
    void timedOutStreamMustRejectLateWriterAndCloseOnce() throws Exception {
        var input = mock(java.io.InputStream.class);
        @SuppressWarnings("unchecked")
        HttpResponse<java.io.InputStream> upstream = mock(HttpResponse.class);
        when(upstream.body()).thenReturn(input);
        when(cognitionPyClient.postStream(eq("/api/cognition/agent/chat/stream"), any())).thenReturn(upstream);
        var request = new CognitionController.ChatRequest();
        request.setSessionId("session-timeout-test");
        request.setRequestId("request-stream-timeout");
        request.setMessage("synthetic");
        var servletRequest = new MockHttpServletRequest();
        var body = assertInstanceOf(CognitionStreamResponse.class,
                controller.streamChatSession(request, servletRequest, new MockHttpServletResponse()).getBody());
        var webRequest = new ServletWebRequest(servletRequest);
        java.util.concurrent.Callable<Void> task = () -> null;

        assertSame(CallableProcessingInterceptor.RESULT_NONE, body.handleTimeout(webRequest, task));
        body.afterCompletion(webRequest, task);
        assertThrows(AsyncRequestNotUsableException.class,
                () -> body.writeTo(new java.io.ByteArrayOutputStream()));
        verify(input).close();
        verify(cognitionPyClient, never()).transferStream(any(), any(), any());
    }

    @Test
    void shouldAnalyzeByLongId() {
        // Given
        Long id = 123L;
        AlertRecord record = AlertRecord.builder()
                .id(id)
                .alertId("alert-123")
                .tenantId(1L).userId(1001L).dedupCount(3).alertType(AlertType.PRICE_SPIKE)
                .symbol("BTC_USDT")
                .triggerTime(LocalDateTime.now())
                .message("Price pump alert")
                .metadata(new HashMap<>())
                .build();
        when(alertService.getAlertById(id)).thenReturn(record);

        WhyResponse whyResponse = WhyResponse.builder()
                .summary("大模型因果总结：这是由于短时间买单激增引起的。")
                .build();
        when(whyEngineService.analyze(any(MarketEvent.class))).thenReturn(whyResponse);

        // When
        ApiResponse<WhyAnalysisView> response = controller.getWhyAnalysis("123");

        // Then
        assertEquals(200, response.getCode());
        assertEquals("Success", response.getMessage());
        assertNotNull(response.getData());
        assertEquals(whyResponse.getSummary(), response.getData().summary());
        assertNoFallbackMetadata(response);

        ArgumentCaptor<MarketEvent> triggerCaptor = ArgumentCaptor.forClass(MarketEvent.class);
        verify(whyEngineService).analyze(triggerCaptor.capture());
        MarketEvent trigger = triggerCaptor.getValue();
        assertEquals("alert-123", trigger.getEventId());
        assertEquals("PRICE_SPIKE", trigger.getEventType());
        assertEquals("BTC_USDT", trigger.getSymbol());
        assertEquals(1L, trigger.getCaseReference().tenantId());
        assertEquals(3L, trigger.getCaseReference().eventRevision());
        assertEquals(1001L, trigger.getCaseOwnerId());
        assertEquals(1001L, trigger.getCaseReader().userId());
        assertFalse(trigger.getCaseReader().admin());

        verify(alertService).updateAlertExplanation(id, whyResponse.getSummary());
    }

    @Test
    void shouldAnalyzeByStringUuid() {
        // Given
        String uuid = "alert-12345-abcde";
        AlertRecord record = AlertRecord.builder()
                .id(789L)
                .alertId(uuid)
                .tenantId(1L).userId(1001L).dedupCount(3).alertType(AlertType.VOLUME_ANOMALY)
                .symbol("ETH_USDT")
                .triggerTime(LocalDateTime.now())
                .message("Volume spike alert")
                .metadata(new HashMap<>())
                .build();

        when(alertService.getAlertByExternalId(uuid)).thenReturn(record);

        WhyResponse whyResponse = WhyResponse.builder()
                .summary("交易量激增分析。")
                .build();
        when(whyEngineService.analyze(any(MarketEvent.class))).thenReturn(whyResponse);

        // When
        ApiResponse<WhyAnalysisView> response = controller.getWhyAnalysis(uuid);

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals(whyResponse.getSummary(), response.getData().summary());
        assertNoFallbackMetadata(response);

        verify(alertService).updateAlertExplanation(789L, whyResponse.getSummary());
    }

    @Test
    void shouldRejectWhyAnalysisWhenAlertHasNoTriggerTime() {
        AlertRecord record = AlertRecord.builder()
                .id(124L)
                .alertId("alert-without-time")
                .tenantId(1L).userId(1001L).dedupCount(3).alertType(AlertType.PRICE_SPIKE)
                .symbol("BTC_USDT")
                .build();
        when(alertService.getAlertById(124L)).thenReturn(record);

        var error = assertThrows(com.crypto.api.exception.BusinessException.class,
                () -> controller.getWhyAnalysis("124"));

        assertEquals("预警缺少有效触发时间", error.getMessage());
        verifyNoInteractions(whyEngineService);
    }

    private void stubWhy(WhyResponse whyResponse) {
        AlertRecord record = AlertRecord.builder().id(321L).alertId("alert-321").tenantId(1L).userId(1001L).dedupCount(3).alertType(AlertType.PRICE_SPIKE)
                .symbol("BTC-USDT").triggerTime(LocalDateTime.now()).message("m").metadata(new HashMap<>()).build();
        when(alertService.getAlertById(321L)).thenReturn(record);
        when(whyEngineService.analyze(any(MarketEvent.class))).thenReturn(whyResponse);
    }

    @Test
    void whyFallbackIsNamedOnlyOnTheEnvelope() throws Exception {
        stubWhy(WhyResponse.builder().summary("模板总结").correlationId("why-321")
                .collectionStatus(Map.of("klines", "UNAVAILABLE"))
                .executionPath("DETERMINISTIC_FALLBACK").degradedReason("Python sidecar returned invalid response").build());

        cognitionHttp().perform(get("/api/cognition/why/321"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("DETERMINISTIC_FALLBACK"))
                .andExpect(jsonPath("$.fallbackReason").value("Python sidecar returned invalid response"))
                .andExpect(jsonPath("$.data.summary").value("模板总结"))
                .andExpect(jsonPath("$.data.correlation_id").value("why-321"))
                .andExpect(jsonPath("$.data.collection_status.klines").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.execution_path").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.degraded_reason").doesNotHaveJsonPath());
    }

    @Test
    void whyFromTheSidecarSaysSoWithoutAReason() {
        stubWhy(WhyResponse.builder().summary("模型总结").executionPath("SIDECAR").build());
        ApiResponse<WhyAnalysisView> response = controller.getWhyAnalysis("321");

        assertEquals("SIDECAR", response.getSource());
        assertNull(response.getFallbackReason());
    }

    @Test
    void chatTemplateFallbackIsNamedOnTheEnvelope() throws Exception {
        // FR-37：此前对话降级只在 data.isTemplateFallback（驼峰），与 Why 口径不同
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setMessage("请诊断");
        request.setRequestId("request-fr37-1");
        when(cognitionPyClient.post(eq("/api/cognition/agent/chat"), any())).thenReturn(objectMapper.readTree(
                "{\"answer\":\"模板\",\"isTemplateFallback\":true,\"fallbackReason\":\"llm_not_configured\"}"));

        var body = controller.runChatSession(request).getBody();

        assertNotNull(body);
        assertEquals("DETERMINISTIC_FALLBACK", body.getSource());
        assertEquals("llm_not_configured", body.getFallbackReason());
        assertTrue(body.getData().path("isTemplateFallback").asBoolean(), "data 内的原字段保留一个版本");
    }

    @Test
    void chatFromTheModelSaysSidecarAndAnAnswerWithoutTheFlagSaysNothing() throws Exception {
        CognitionController.ChatRequest request = new CognitionController.ChatRequest();
        request.setMessage("请诊断");
        request.setRequestId("request-fr37-2");
        when(cognitionPyClient.post(eq("/api/cognition/agent/chat"), any()))
                .thenReturn(objectMapper.readTree("{\"answer\":\"模型\",\"isTemplateFallback\":false}"))
                .thenReturn(objectMapper.readTree("{\"answer\":\"旧版 sidecar\"}"));

        var sidecar = controller.runChatSession(request).getBody();
        assertNotNull(sidecar);
        assertEquals("SIDECAR", sidecar.getSource());
        assertNull(sidecar.getFallbackReason());

        // 不知道是否降级时不猜
        var unknown = controller.runChatSession(request).getBody();
        assertNotNull(unknown);
        assertNoFallbackMetadata(unknown);
    }

    @Test
    void compileCepRuleShouldReturnValidatedSidecarTextWithoutFallbackMetadata() {
        CognitionController.CepCompileRequest request = new CognitionController.CepCompileRequest();
        request.setSymbol("BTC-USDT");
        request.setRule("5分钟上涨超过3%");
        when(cepRuleCompiler.compile("5分钟上涨超过3%", "BTC-USDT")).thenReturn("{\"rule\":\"ok\"}");

        ApiResponse<String> response = controller.compileCepRule(request);

        assertEquals(200, response.getCode());
        assertEquals("{\"rule\":\"ok\"}", response.getData());
        assertNoFallbackMetadata(response);
    }

    @Test
    void shouldSubmitFeedbackSuccessfully() {
        LocalDateTime now = DateTimeUtil.nowUtc();
        LocalDateTime trigger = now.minusMinutes(5);
        when(alertService.getAlertById(123L)).thenReturn(AlertRecord.builder()
                .id(123L).alertId("alert-123").symbol("BTC-USDT").triggerTime(trigger).build());
        FeedbackRequest request = FeedbackRequest.builder()
                .alertId("123")
                .symbol("client-symbol")
                .alertTime(trigger.minusYears(1))
                .readTime(trigger.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
                .decisionTime(now.plusYears(1))
                .decisionAction("UNSURE")
                .userFeedback("Great catch!")
                .build();

        ApiResponse<Void> response = controller.submitFeedback(request);

        assertEquals(200, response.getCode());
        var feedback = ArgumentCaptor.forClass(FeedbackEvent.class);
        verify(feedbackLogger).logFeedbackAsync(feedback.capture());
        FeedbackEvent event = feedback.getValue();
        assertEquals(1L, event.tenantId());
        assertEquals("alert-123", event.alertId());
        assertEquals("BTC-USDT", event.symbol());
        assertEquals(trigger, event.alertTime());
        assertEquals(request.getReadTime(), event.readTime());
        assertEquals(FeedbackEvent.DecisionAction.UNSURE, event.decisionAction());
        assertFalse(event.decisionTime().isBefore(now));
        assertFalse(event.decisionTime().isAfter(DateTimeUtil.nowUtc()));

        doThrow(new java.util.concurrent.RejectedExecutionException("full"))
                .when(feedbackLogger).logFeedbackAsync(any(FeedbackEvent.class));
        assertEquals(503, assertThrows(BusinessException.class, () -> controller.submitFeedback(request))
                .getHttpStatus().value());
    }

    @Test
    void feedbackRequiresAnAccessibleAlertAndValidTimingAndAction() {
        LocalDateTime now = DateTimeUtil.nowUtc();
        FeedbackRequest request = FeedbackRequest.builder()
                .alertId("alert-external").readTime(now.minusMinutes(2)).decisionAction("ACCEPT").build();
        assertEquals(404, assertThrows(BusinessException.class, () -> controller.submitFeedback(request))
                .getHttpStatus().value());
        verify(alertService).getAlertByExternalId("alert-external");

        when(alertService.getAlertByExternalId("alert-external")).thenReturn(AlertRecord.builder()
                .alertId("alert-external").symbol("BTC-USDT").triggerTime(now.minusMinutes(1)).build());
        assertEquals(400, assertThrows(BusinessException.class, () -> controller.submitFeedback(request))
                .getHttpStatus().value());

        request.setReadTime(now);
        request.setDecisionAction("UNKNOWN");
        assertEquals(400, assertThrows(BusinessException.class, () -> controller.submitFeedback(request))
                .getHttpStatus().value());
        verifyNoInteractions(feedbackLogger);
    }

    @Test
    void trackKpiEventShouldNotBlockUserFlowWhenEventSinkFails() {
        CognitionController.KpiEventRequest request = new CognitionController.KpiEventRequest();
        request.setEventType("agent_chat_response");
        request.setAlertId("agent:session-1:message-1");
        request.setSymbol("BTC-USDT");
        request.setLatencyMs(120L);
        request.setClientTs(1_787_000_000_000L);
        request.setExtra("{\"grounded\":true,\"evidenceCount\":2}");
        doThrow(new RuntimeException("clickhouse unavailable"))
                .when(kpiEventService)
                .recordClientEvent(
                        request.getEventType(),
                        request.getAlertId(),
                        request.getSymbol(),
                        request.getLatencyMs(),
                        request.getClientTs(),
                        request.getExtra(),
                        1L
                );

        ApiResponse<Void> response = controller.trackKpiEvent(request);

        assertEquals(200, response.getCode());
        verify(kpiEventService).recordClientEvent(
                request.getEventType(),
                request.getAlertId(),
                request.getSymbol(),
                request.getLatencyMs(),
                request.getClientTs(),
                request.getExtra(),
                1L
        );
    }

    @Test
    void trackKpiEventShouldNotLogEventExtraWhenEventSinkFails() {
        CognitionController.KpiEventRequest request = new CognitionController.KpiEventRequest();
        request.setEventType("agent_chat_response");
        request.setAlertId("agent:session-1:message-1");
        request.setSymbol("BTC-USDT");
        request.setLatencyMs(120L);
        request.setClientTs(1_787_000_000_000L);
        request.setExtra("{\"secretPayload\":\"must-not-log\"}");
        doThrow(new RuntimeException("clickhouse failed for payload must-not-log"))
                .when(kpiEventService)
                .recordClientEvent(
                        request.getEventType(),
                        request.getAlertId(),
                        request.getSymbol(),
                        request.getLatencyMs(),
                        request.getClientTs(),
                        request.getExtra(),
                        1L
                );
        Logger logger = (Logger) LoggerFactory.getLogger(CognitionController.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ApiResponse<Void> response = controller.trackKpiEvent(request);

            assertEquals(200, response.getCode());
            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
            }
            String logText = logs.toString();
            assertFalse(logText.contains("must-not-log"));
            assertTrue(logText.contains("RuntimeException"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void shouldGetKpiReportSuccessfully() {
        // Given
        AtomicBoolean fixedHorizonQueried = new AtomicBoolean(false);
        AtomicBoolean decisionQualityFactQueried = new AtomicBoolean(false);
        AtomicBoolean decisionQualitySourceBreakdownQueried = new AtomicBoolean(false);
        CognitionKpiResponse expectedKpi = CognitionKpiResponse.builder()
                .mttdMs(15000)
                .totalDecisions(10)
                .acceptCount(6)
                .rejectCount(3)
                .holdCount(1)
                .unsureCount(1)
                .acceptedRecommendationRate(0.6)
                .agentChatCount(5)
                .agentGroundedCount(4)
                .agentMissingEvidenceCount(1)
                .agentGroundedRate(0.8)
                .agentFeedbackCount(3)
                .agentHelpfulCount(2)
                .agentMisleadingCount(1)
                .agentHelpfulRate(0.6667)
                .agentAdoptedCount(2)
                .agentIgnoredCount(1)
                .agentAdoptionRate(0.6667)
                .alertBriefCount(4)
                .alertBriefProvenanceWarningCount(1)
                .alertBriefProvenanceWarningRate(0.25)
                .decisionQualityFactCount(8)
                .decisionQualitySuggestionCount(6)
                .decisionQualityFeedbackLinkedCount(3)
                .decisionQualityOutcomeLinkedCount(2)
                .decisionQualityEvidenceLinkedCount(4)
                .decisionQualityFeedbackLinkedRate(0.5)
                .decisionQualityOutcomeLinkedRate(0.3333)
                .decisionQualityEvidenceLinkedRate(0.6667)
                .decisionQualityModelSignalSuggestionCount(3)
                .decisionQualityModelSignalOutcomeLinkedCount(2)
                .decisionQualityModelSignalOutcomeLinkedRate(0.6667)
                .decisionQualityReadinessStatus("INSUFFICIENT_SAMPLE")
                .decisionQualityReadinessReason("suggestion_sample_below_minimum")
                .decisionQualityMinSuggestionCount(30)
                .decisionQualityMaxSyntheticOutcomeRate(0.2)
                .decisionQualitySyntheticOutcomeRate(0.5)
                .decisionQualityOutcomeEvaluatedCount(2)
                .decisionQualityOutcomeEvaluationCoverageRate(1.0)
                .decisionQualityOutcomeEvaluationInvalidCount(1)
                .decisionQualityOutcomeEvaluationInvalidRate(0.5)
                .decisionQualityAvgOutcomeEvaluationLagMs(60000.0)
                .decisionQualityLatestOutcomeEvaluatedAtMs(1717000060000L)
                .decisionQualityScopeSymbol("ALL")
                .decisionQualityScopeOutcomeHorizonMinutes("ALL")
                .decisionQualityScopeLookbackHours("ALL")
                .decisionQualityScopeWindowAnchor("DECISION_TRIGGER_TS_MS")
                .decisionQualitySourceBreakdown(List.of(
                        DecisionQualitySourceKpi.builder()
                                .decisionSource("MODEL_SIGNAL")
                                .suggestionCount(3)
                                .feedbackLinkedCount(0)
                                .outcomeLinkedCount(2)
                                .evidenceLinkedCount(0)
                                .feedbackLinkedRate(0.0)
                                .outcomeLinkedRate(0.6667)
                                .evidenceLinkedRate(0.0)
                                .previousSuggestionCount(2)
                                .previousOutcomeLinkedCount(1)
                                .previousOutcomeLinkedRate(0.5)
                                .outcomeLinkedRateDelta(0.1667)
                                .previousOutcomeHitRate(0.25)
                                .outcomeHitRateDelta(0.25)
                                .previousAvgOutcomeAlignedReturnBps(4.25)
                                .avgOutcomeAlignedReturnBpsDelta(4.0)
                                .previousAvgOutcomeMaeBps(6.25)
                                .avgOutcomeMaeBpsDelta(-1.5)
                                .previousOutcomeReturnSampleCount(2)
                                .previousOutcomeMaeSampleCount(2)
                                .outcomeHitRate(0.5)
                                .avgOutcomeAlignedReturnBps(8.25)
                                .avgOutcomeMaeBps(4.75)
                                .outcomeReturnSampleCount(2)
                                .outcomeMaeSampleCount(2)
                                .p10OutcomeAlignedReturnBps(-2.5)
                                .p50OutcomeAlignedReturnBps(7.75)
                                .p95OutcomeMaeBps(19.5)
                                .observedOutcomeCount(0)
                                .derivedOutcomeCount(2)
                                .syntheticOutcomeCount(0)
                                .syntheticOutcomeRate(0.0)
                                .readinessStatus("INSUFFICIENT_SAMPLE")
                                .readinessReason("suggestion_sample_below_minimum")
                                .minSuggestionCount(30)
                                .maxSyntheticOutcomeRate(0.2)
                                .build(),
                        DecisionQualitySourceKpi.builder()
                                .decisionSource("PAPER_TRADING")
                                .suggestionCount(2)
                                .feedbackLinkedCount(1)
                                .outcomeLinkedCount(1)
                                .evidenceLinkedCount(1)
                                .feedbackLinkedRate(0.5)
                                .outcomeLinkedRate(0.5)
                                .evidenceLinkedRate(0.5)
                                .previousSuggestionCount(4)
                                .previousOutcomeLinkedCount(1)
                                .previousOutcomeLinkedRate(0.25)
                                .outcomeLinkedRateDelta(0.25)
                                .previousOutcomeHitRate(0.5)
                                .outcomeHitRateDelta(0.5)
                                .previousAvgOutcomeAlignedReturnBps(-1.0)
                                .avgOutcomeAlignedReturnBpsDelta(13.5)
                                .previousAvgOutcomeMaeBps(9.0)
                                .avgOutcomeMaeBpsDelta(-3.0)
                                .previousOutcomeReturnSampleCount(1)
                                .previousOutcomeMaeSampleCount(1)
                                .outcomeHitRate(1.0)
                                .avgOutcomeAlignedReturnBps(12.5)
                                .avgOutcomeMaeBps(6.0)
                                .outcomeReturnSampleCount(1)
                                .outcomeMaeSampleCount(1)
                                .p10OutcomeAlignedReturnBps(4.0)
                                .p50OutcomeAlignedReturnBps(12.5)
                                .p95OutcomeMaeBps(18.0)
                                .observedOutcomeCount(0)
                                .derivedOutcomeCount(0)
                                .syntheticOutcomeCount(1)
                                .syntheticOutcomeRate(1.0)
                                .readinessStatus("INSUFFICIENT_SAMPLE")
                                .readinessReason("suggestion_sample_below_minimum")
                                .minSuggestionCount(30)
                                .maxSyntheticOutcomeRate(0.2)
                                .build(),
                        DecisionQualitySourceKpi.builder()
                                .decisionSource("AGENT_CHAT")
                                .suggestionCount(1)
                                .feedbackLinkedCount(1)
                                .outcomeLinkedCount(0)
                                .evidenceLinkedCount(1)
                                .feedbackLinkedRate(1.0)
                                .outcomeLinkedRate(0.0)
                                .evidenceLinkedRate(1.0)
                                .previousSuggestionCount(0)
                                .previousOutcomeLinkedCount(0)
                                .previousOutcomeLinkedRate(0.0)
                                .outcomeLinkedRateDelta(0.0)
                                .previousOutcomeHitRate(0.0)
                                .outcomeHitRateDelta(0.0)
                                .previousAvgOutcomeAlignedReturnBps(0.0)
                                .avgOutcomeAlignedReturnBpsDelta(0.0)
                                .previousAvgOutcomeMaeBps(0.0)
                                .avgOutcomeMaeBpsDelta(0.0)
                                .previousOutcomeReturnSampleCount(0)
                                .previousOutcomeMaeSampleCount(0)
                                .outcomeHitRate(0.0)
                                .avgOutcomeAlignedReturnBps(0.0)
                                .avgOutcomeMaeBps(0.0)
                                .outcomeReturnSampleCount(0)
                                .outcomeMaeSampleCount(0)
                                .p10OutcomeAlignedReturnBps(0.0)
                                .p50OutcomeAlignedReturnBps(0.0)
                                .p95OutcomeMaeBps(0.0)
                                .observedOutcomeCount(0)
                                .derivedOutcomeCount(0)
                                .syntheticOutcomeCount(0)
                                .syntheticOutcomeRate(0.0)
                                .readinessStatus("INSUFFICIENT_SAMPLE")
                                .readinessReason("suggestion_sample_below_minimum")
                                .minSuggestionCount(30)
                                .maxSyntheticOutcomeRate(0.2)
                                .build()
                ))
                .paperTradingSignalCount(3)
                .paperTradingRealtimeCount(2)
                .paperTradingManualCount(1)
                .paperTradingRealtimeRate(0.6667)
                .paperTradingOutcomeCount(2)
                .paperTradingAvgReturnPct(1.85)
                .paperTradingAvgMaxDrawdownPct(0.55)
                .paperTradingAvgWinRatePct(50.0)
                .paperTradingDirectionEvaluatedCount(2)
                .paperTradingDirectionHitCount(1)
                .paperTradingDirectionHitRate(0.5)
                .paperTradingRiskEvaluatedCount(2)
                .paperTradingRiskBreachCount(1)
                .paperTradingRiskBreachRate(0.5)
                .paperTradingRiskBreachThresholdPct(2.0)
                .paperTradingFixedHorizonOutcomeCount(2)
                .paperTradingFixedHorizonHitRate(0.5)
                .paperTradingFixedHorizonAvgReturnBps(12.5)
                .paperTradingFixedHorizonAvgAlignedReturnBps(8.25)
                .paperTradingFixedHorizonAvgMaeBps(4.75)
                .paperTradingFixedHorizonOutcomeMode("FIXED_HORIZON")
                .paperTradingFixedHorizonRiskMetricType("MAX_ADVERSE_EXCURSION")
                .build();

        when(clickHouseJdbcTemplate.query(anyString(), anyResultSetExtractor(), eq(1L)))
                .thenAnswer(invocation -> {
                    String sql = invocation.getArgument(0);
                    ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    if (sql.contains("cog_feedback_log")) {
                        assertTrue(sql.contains("decision_action = 'UNSURE'"));
                        assertTrue(sql.contains("accepted_recommendation_rate"));
                        when(rs.next()).thenReturn(true);
                        when(rs.getLong("mttd_ms")).thenReturn(15000L);
                        when(rs.getLong("total_decisions")).thenReturn(10L);
                        when(rs.getLong("accept_count")).thenReturn(6L);
                        when(rs.getLong("reject_count")).thenReturn(3L);
                        when(rs.getLong("unsure_count")).thenReturn(1L);
                        when(rs.getDouble("accepted_recommendation_rate")).thenReturn(0.6);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("cog_kpi_event") && sql.contains("agent_chat_response")) {
                        assertTrue(sql.contains("agent_chat_response"));
                        assertTrue(sql.contains("agent_chat_feedback"));
                        assertTrue(sql.contains("agent_grounded_rate"));
                        assertTrue(sql.contains("agent_traceable_rate"));
                        assertTrue(sql.contains("decisionTraceId"));
                        assertTrue(sql.contains("decisionTriggerTimestamp"));
                        assertTrue(sql.contains("agent_helpful_rate"));
                        assertTrue(sql.contains("agent_adoption_rate"));
                        when(rs.next()).thenReturn(true);
                        when(rs.getLong("agent_chat_count")).thenReturn(5L);
                        when(rs.getLong("agent_grounded_count")).thenReturn(4L);
                        when(rs.getLong("agent_missing_evidence_count")).thenReturn(1L);
                        when(rs.getDouble("agent_grounded_rate")).thenReturn(0.8);
                        when(rs.getLong("agent_traceable_count")).thenReturn(4L);
                        when(rs.getDouble("agent_traceable_rate")).thenReturn(0.8);
                        when(rs.getLong("agent_feedback_count")).thenReturn(3L);
                        when(rs.getLong("agent_helpful_count")).thenReturn(2L);
                        when(rs.getLong("agent_misleading_count")).thenReturn(1L);
                        when(rs.getDouble("agent_helpful_rate")).thenReturn(0.6667);
                        when(rs.getLong("agent_adopted_count")).thenReturn(2L);
                        when(rs.getLong("agent_ignored_count")).thenReturn(1L);
                        when(rs.getDouble("agent_adoption_rate")).thenReturn(0.6667);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("cog_kpi_event") && sql.contains("alert_brief_generated")) {
                        assertTrue(sql.contains("alert_brief_count"));
                        assertTrue(sql.contains("alert_brief_provenance_warning_count"));
                        assertTrue(sql.contains("alert_brief_provenance_warning_rate"));
                        assertTrue(sql.contains("hasProvenanceWarning"));
                        when(rs.next()).thenReturn(true);
                        when(rs.getLong("alert_brief_count")).thenReturn(4L);
                        when(rs.getLong("alert_brief_provenance_warning_count")).thenReturn(1L);
                        when(rs.getDouble("alert_brief_provenance_warning_rate")).thenReturn(0.25);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("ads_decision_quality_horizon_fact")) {
                        assertTrue(sql.contains("outcome_horizon_minutes"));
                        assertTrue(sql.contains("avg_net_aligned_return_bps"));
                        assertTrue(sql.contains("avg_buy_hold_net_return_bps"));
                        assertTrue(sql.contains("stddevSampIf"));
                        when(rs.next()).thenReturn(false);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("ads_decision_quality_fact") && sql.contains("GROUP BY decision_source")) {
                        decisionQualitySourceBreakdownQueried.set(true);
                        assertTrue(sql.contains("decision_source"));
                        assertTrue(sql.contains("suggestion_count"));
                        assertTrue(sql.contains("feedback_linked_rate"));
                        assertTrue(sql.contains("outcome_linked_rate"));
                        assertTrue(sql.contains("evidence_linked_rate"));
                        assertTrue(sql.contains("previous_suggestion_count"));
                        assertTrue(sql.contains("previous_outcome_linked_count"));
                        assertTrue(sql.contains("previous_outcome_linked_rate"));
                        assertTrue(sql.contains("outcome_linked_rate_delta"));
                        assertTrue(sql.contains("previous_outcome_hit_rate"));
                        assertTrue(sql.contains("outcome_hit_rate_delta"));
                        assertTrue(sql.contains("previous_avg_outcome_aligned_return_bps"));
                        assertTrue(sql.contains("avg_outcome_aligned_return_bps_delta"));
                        assertTrue(sql.contains("previous_avg_outcome_mae_bps"));
                        assertTrue(sql.contains("avg_outcome_mae_bps_delta"));
                        assertTrue(sql.contains("previous_outcome_return_sample_count"));
                        assertTrue(sql.contains("previous_outcome_mae_sample_count"));
                        assertTrue(sql.contains("outcome_hit_rate"));
                        assertTrue(sql.contains("avg_outcome_aligned_return_bps"));
                        assertTrue(sql.contains("avg_outcome_mae_bps"));
                        assertTrue(sql.contains("outcome_return_sample_count"));
                        assertTrue(sql.contains("outcome_mae_sample_count"));
                        assertTrue(sql.contains("p10_outcome_aligned_return_bps"));
                        assertTrue(sql.contains("p50_outcome_aligned_return_bps"));
                        assertTrue(sql.contains("p95_outcome_mae_bps"));
                        assertTrue(sql.contains("quantileExactIf(0.1)"));
                        assertTrue(sql.contains("quantileExactIf(0.5)"));
                        assertTrue(sql.contains("quantileExactIf(0.95)"));
                        assertTrue(sql.contains("outcome_aligned_return_bps"));
                        assertTrue(sql.contains("outcome_max_adverse_excursion_bps"));
                        assertTrue(sql.contains("observed_outcome_count"));
                        assertTrue(sql.contains("derived_outcome_count"));
                        assertTrue(sql.contains("synthetic_outcome_count"));
                        assertTrue(sql.contains("synthetic_outcome_rate"));
                        assertTrue(sql.contains("readiness_status"));
                        assertTrue(sql.contains("readiness_reason"));
                        assertTrue(sql.contains("min_suggestion_count"));
                        assertTrue(sql.contains("max_synthetic_outcome_rate"));
                        assertTrue(sql.contains("outcome_provenance = 'OBSERVED'"));
                        assertTrue(sql.contains("outcome_provenance = 'DERIVED'"));
                        assertTrue(sql.contains("outcome_provenance = 'SYNTHETIC'"));
                        assertTrue(sql.contains("ORDER BY suggestion_count DESC"));
                        when(rs.next()).thenReturn(true, true, true, false);
                        when(rs.getString("decision_source")).thenReturn("MODEL_SIGNAL", "PAPER_TRADING", "AGENT_CHAT");
                        when(rs.getLong("suggestion_count")).thenReturn(3L, 2L, 1L);
                        when(rs.getLong("feedback_linked_count")).thenReturn(0L, 1L, 1L);
                        when(rs.getLong("outcome_linked_count")).thenReturn(2L, 1L, 0L);
                        when(rs.getLong("evidence_linked_count")).thenReturn(0L, 1L, 1L);
                        when(rs.getDouble("feedback_linked_rate")).thenReturn(0.0, 0.5, 1.0);
                        when(rs.getDouble("outcome_linked_rate")).thenReturn(0.6667, 0.5, 0.0);
                        when(rs.getDouble("evidence_linked_rate")).thenReturn(0.0, 0.5, 1.0);
                        when(rs.getLong("previous_suggestion_count")).thenReturn(2L, 4L, 0L);
                        when(rs.getLong("previous_outcome_linked_count")).thenReturn(1L, 1L, 0L);
                        when(rs.getDouble("previous_outcome_linked_rate")).thenReturn(0.5, 0.25, 0.0);
                        when(rs.getDouble("outcome_linked_rate_delta")).thenReturn(0.1667, 0.25, 0.0);
                        when(rs.getDouble("previous_outcome_hit_rate")).thenReturn(0.25, 0.5, 0.0);
                        when(rs.getDouble("outcome_hit_rate_delta")).thenReturn(0.25, 0.5, 0.0);
                        when(rs.getDouble("previous_avg_outcome_aligned_return_bps"))
                                .thenReturn(4.25, -1.0, 0.0);
                        when(rs.getDouble("avg_outcome_aligned_return_bps_delta"))
                                .thenReturn(4.0, 13.5, 0.0);
                        when(rs.getDouble("previous_avg_outcome_mae_bps")).thenReturn(6.25, 9.0, 0.0);
                        when(rs.getDouble("avg_outcome_mae_bps_delta")).thenReturn(-1.5, -3.0, 0.0);
                        when(rs.getLong("previous_outcome_return_sample_count")).thenReturn(2L, 1L, 0L);
                        when(rs.getLong("previous_outcome_mae_sample_count")).thenReturn(2L, 1L, 0L);
                        when(rs.getDouble("outcome_hit_rate")).thenReturn(0.5, 1.0, 0.0);
                        when(rs.getDouble("avg_outcome_aligned_return_bps")).thenReturn(8.25, 12.5, 0.0);
                        when(rs.getDouble("avg_outcome_mae_bps")).thenReturn(4.75, 6.0, 0.0);
                        when(rs.getLong("outcome_return_sample_count")).thenReturn(2L, 1L, 0L);
                        when(rs.getLong("outcome_mae_sample_count")).thenReturn(2L, 1L, 0L);
                        when(rs.getDouble("p10_outcome_aligned_return_bps")).thenReturn(-2.5, 4.0, 0.0);
                        when(rs.getDouble("p50_outcome_aligned_return_bps")).thenReturn(7.75, 12.5, 0.0);
                        when(rs.getDouble("p95_outcome_mae_bps")).thenReturn(19.5, 18.0, 0.0);
                        when(rs.getLong("observed_outcome_count")).thenReturn(0L, 0L, 0L);
                        when(rs.getLong("derived_outcome_count")).thenReturn(2L, 0L, 0L);
                        when(rs.getLong("synthetic_outcome_count")).thenReturn(0L, 1L, 0L);
                        when(rs.getDouble("synthetic_outcome_rate")).thenReturn(0.0, 1.0, 0.0);
                        when(rs.getString("readiness_status"))
                                .thenReturn("INSUFFICIENT_SAMPLE", "INSUFFICIENT_SAMPLE", "INSUFFICIENT_SAMPLE");
                        when(rs.getString("readiness_reason"))
                                .thenReturn(
                                        "suggestion_sample_below_minimum",
                                        "suggestion_sample_below_minimum",
                                        "suggestion_sample_below_minimum"
                                );
                        when(rs.getLong("min_suggestion_count")).thenReturn(30L, 30L, 30L);
                        when(rs.getDouble("max_synthetic_outcome_rate")).thenReturn(0.2, 0.2, 0.2);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("ads_decision_quality_fact")) {
                        decisionQualityFactQueried.set(true);
                        assertTrue(sql.contains("decision_quality_fact_count"));
                        assertTrue(sql.contains("decision_quality_suggestion_count"));
                        assertTrue(sql.contains("decision_quality_feedback_linked_rate"));
                        assertTrue(sql.contains("decision_quality_outcome_linked_rate"));
                        assertTrue(sql.contains("decision_quality_evidence_linked_rate"));
                        assertTrue(sql.contains("decision_quality_model_signal_suggestion_count"));
                        assertTrue(sql.contains("decision_quality_model_signal_outcome_linked_count"));
                        assertTrue(sql.contains("decision_quality_model_signal_outcome_linked_rate"));
                        assertTrue(sql.contains("decision_quality_synthetic_outcome_rate"));
                        assertTrue(sql.contains("decision_quality_outcome_evaluated_count"));
                        assertTrue(sql.contains("decision_quality_outcome_evaluation_coverage_rate"));
                        assertTrue(sql.contains("decision_quality_outcome_evaluation_invalid_count"));
                        assertTrue(sql.contains("decision_quality_outcome_evaluation_invalid_rate"));
                        assertTrue(sql.contains("decision_quality_avg_outcome_evaluation_lag_ms"));
                        assertTrue(sql.contains("decision_quality_latest_outcome_evaluated_at_ms"));
                        assertTrue(sql.contains("outcome_evaluated_at_ms"));
                        assertTrue(sql.contains("decision_trigger_ts_ms"));
                        assertTrue(sql.contains("outcome_evaluated_at_ms < decision_trigger_ts_ms"));
                        assertTrue(sql.contains("outcome_evaluated_at_ms >= decision_trigger_ts_ms"));
                        assertTrue(sql.contains("outcome_provenance = 'SYNTHETIC'"));
                        assertTrue(sql.contains("decision_source = 'MODEL_SIGNAL'"));
                        assertTrue(sql.contains("has_suggestion"));
                        assertTrue(sql.contains("has_feedback"));
                        assertTrue(sql.contains("has_outcome"));
                        assertTrue(sql.contains("has_evidence_interaction"));
                        when(rs.next()).thenReturn(true);
                        when(rs.getLong("decision_quality_fact_count")).thenReturn(8L);
                        when(rs.getLong("decision_quality_suggestion_count")).thenReturn(6L);
                        when(rs.getLong("decision_quality_feedback_linked_count")).thenReturn(3L);
                        when(rs.getLong("decision_quality_outcome_linked_count")).thenReturn(2L);
                        when(rs.getLong("decision_quality_evidence_linked_count")).thenReturn(4L);
                        when(rs.getDouble("decision_quality_feedback_linked_rate")).thenReturn(0.5);
                        when(rs.getDouble("decision_quality_outcome_linked_rate")).thenReturn(0.3333);
                        when(rs.getDouble("decision_quality_evidence_linked_rate")).thenReturn(0.6667);
                        when(rs.getLong("decision_quality_model_signal_suggestion_count")).thenReturn(3L);
                        when(rs.getLong("decision_quality_model_signal_outcome_linked_count")).thenReturn(2L);
                        when(rs.getDouble("decision_quality_model_signal_outcome_linked_rate")).thenReturn(0.6667);
                        when(rs.getDouble("decision_quality_synthetic_outcome_rate")).thenReturn(0.5);
                        when(rs.getLong("decision_quality_outcome_evaluated_count")).thenReturn(2L);
                        when(rs.getDouble("decision_quality_outcome_evaluation_coverage_rate")).thenReturn(1.0);
                        when(rs.getLong("decision_quality_outcome_evaluation_invalid_count")).thenReturn(1L);
                        when(rs.getDouble("decision_quality_outcome_evaluation_invalid_rate")).thenReturn(0.5);
                        when(rs.getDouble("decision_quality_avg_outcome_evaluation_lag_ms")).thenReturn(60000.0);
                        when(rs.getLong("decision_quality_latest_outcome_evaluated_at_ms"))
                                .thenReturn(1717000060000L);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("cog_kpi_event") && sql.contains("paper_trading_signal")) {
                        assertTrue(sql.contains("paper_trading_realtime_rate"));
                        assertTrue(sql.contains("paper_trading_traceable_rate"));
                        assertTrue(sql.contains("decisionTraceId"));
                        assertTrue(sql.contains("decisionTriggerTimestamp"));
                        assertTrue(sql.contains("paper_trading_outcome_count"));
                        assertTrue(sql.contains("resultTotalReturnPct"));
                        assertTrue(sql.contains("paper_trading_direction_hit_rate"));
                        assertTrue(sql.contains("JSONExtractString(extra_json, 'signal') = 'BUY'"));
                        assertTrue(sql.contains("JSONExtractString(extra_json, 'signal') = 'SELL'"));
                        assertTrue(sql.contains("paper_trading_risk_breach_rate"));
                        assertTrue(sql.contains("resultMaxDrawdownPct"));
                        assertTrue(sql.contains(">= 2.0"));
                        when(rs.next()).thenReturn(true);
                        when(rs.getLong("paper_trading_signal_count")).thenReturn(3L);
                        when(rs.getLong("paper_trading_realtime_count")).thenReturn(2L);
                        when(rs.getLong("paper_trading_manual_count")).thenReturn(1L);
                        when(rs.getDouble("paper_trading_realtime_rate")).thenReturn(0.6667);
                        when(rs.getLong("paper_trading_traceable_count")).thenReturn(2L);
                        when(rs.getDouble("paper_trading_traceable_rate")).thenReturn(0.6667);
                        when(rs.getLong("paper_trading_outcome_count")).thenReturn(2L);
                        when(rs.getDouble("paper_trading_avg_return_pct")).thenReturn(1.85);
                        when(rs.getDouble("paper_trading_avg_max_drawdown_pct")).thenReturn(0.55);
                        when(rs.getDouble("paper_trading_avg_win_rate_pct")).thenReturn(50.0);
                        when(rs.getLong("paper_trading_direction_evaluated_count")).thenReturn(2L);
                        when(rs.getLong("paper_trading_direction_hit_count")).thenReturn(1L);
                        when(rs.getDouble("paper_trading_direction_hit_rate")).thenReturn(0.5);
                        when(rs.getLong("paper_trading_risk_evaluated_count")).thenReturn(2L);
                        when(rs.getLong("paper_trading_risk_breach_count")).thenReturn(1L);
                        when(rs.getDouble("paper_trading_risk_breach_rate")).thenReturn(0.5);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("ads_paper_trading_fixed_horizon_outcome_1m")) {
                        fixedHorizonQueried.set(true);
                        assertTrue(sql.contains("paper_trading_fixed_horizon_outcome_count"));
                        assertTrue(sql.contains("paper_trading_fixed_horizon_hit_rate"));
                        assertTrue(sql.contains("avg(return_bps)"));
                        assertTrue(sql.contains("avg(aligned_return_bps)"));
                        assertTrue(sql.contains("avg(max_adverse_excursion_bps)"));
                        when(rs.next()).thenReturn(true);
                        when(rs.getLong("paper_trading_fixed_horizon_outcome_count")).thenReturn(2L);
                        when(rs.getDouble("paper_trading_fixed_horizon_hit_rate")).thenReturn(0.5);
                        when(rs.getDouble("paper_trading_fixed_horizon_avg_return_bps")).thenReturn(12.5);
                        when(rs.getDouble("paper_trading_fixed_horizon_avg_aligned_return_bps")).thenReturn(8.25);
                        when(rs.getDouble("paper_trading_fixed_horizon_avg_mae_bps")).thenReturn(4.75);
                        return extractor.extractData(rs);
                    }
                    fail("Unexpected KPI SQL: " + sql);
                    return null;
                });

        // When
        ApiResponse<CognitionKpiResponse> response = controller.getKpiReport();

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals(15000, response.getData().getMttdMs());
        assertEquals(10, response.getData().getTotalDecisions());
        assertEquals(6, response.getData().getAcceptCount());
        assertEquals(3, response.getData().getRejectCount());
        assertEquals(1, response.getData().getHoldCount());
        assertEquals(1, response.getData().getUnsureCount());
        assertEquals(0.6, response.getData().getAcceptedRecommendationRate(), 0.0001);
        assertEquals(5, response.getData().getAgentChatCount());
        assertEquals(4, response.getData().getAgentGroundedCount());
        assertEquals(1, response.getData().getAgentMissingEvidenceCount());
        assertEquals(0.8, response.getData().getAgentGroundedRate(), 0.0001);
        assertEquals(4, response.getData().getAgentTraceableCount());
        assertEquals(0.8, response.getData().getAgentTraceableRate(), 0.0001);
        assertEquals(3, response.getData().getAgentFeedbackCount());
        assertEquals(2, response.getData().getAgentHelpfulCount());
        assertEquals(1, response.getData().getAgentMisleadingCount());
        assertEquals(0.6667, response.getData().getAgentHelpfulRate(), 0.0001);
        assertEquals(2, response.getData().getAgentAdoptedCount());
        assertEquals(1, response.getData().getAgentIgnoredCount());
        assertEquals(0.6667, response.getData().getAgentAdoptionRate(), 0.0001);
        assertEquals(expectedKpi.getAlertBriefCount(), response.getData().getAlertBriefCount());
        assertEquals(
                expectedKpi.getAlertBriefProvenanceWarningCount(),
                response.getData().getAlertBriefProvenanceWarningCount()
        );
        assertEquals(
                expectedKpi.getAlertBriefProvenanceWarningRate(),
                response.getData().getAlertBriefProvenanceWarningRate(),
                0.0001
        );
        assertTrue(decisionQualityFactQueried.get());
        assertEquals(expectedKpi.getDecisionQualityFactCount(), response.getData().getDecisionQualityFactCount());
        assertEquals(
                expectedKpi.getDecisionQualitySuggestionCount(),
                response.getData().getDecisionQualitySuggestionCount()
        );
        assertEquals(
                expectedKpi.getDecisionQualityFeedbackLinkedCount(),
                response.getData().getDecisionQualityFeedbackLinkedCount()
        );
        assertEquals(
                expectedKpi.getDecisionQualityOutcomeLinkedCount(),
                response.getData().getDecisionQualityOutcomeLinkedCount()
        );
        assertEquals(
                expectedKpi.getDecisionQualityEvidenceLinkedCount(),
                response.getData().getDecisionQualityEvidenceLinkedCount()
        );
        assertEquals(
                expectedKpi.getDecisionQualityFeedbackLinkedRate(),
                response.getData().getDecisionQualityFeedbackLinkedRate(),
                0.0001
        );
        assertEquals(
                expectedKpi.getDecisionQualityOutcomeLinkedRate(),
                response.getData().getDecisionQualityOutcomeLinkedRate(),
                0.0001
        );
        assertEquals(
                expectedKpi.getDecisionQualityEvidenceLinkedRate(),
                response.getData().getDecisionQualityEvidenceLinkedRate(),
                0.0001
        );
        assertEquals(
                expectedKpi.getDecisionQualityModelSignalSuggestionCount(),
                response.getData().getDecisionQualityModelSignalSuggestionCount()
        );
        assertEquals(
                expectedKpi.getDecisionQualityModelSignalOutcomeLinkedCount(),
                response.getData().getDecisionQualityModelSignalOutcomeLinkedCount()
        );
        assertEquals(
                expectedKpi.getDecisionQualityModelSignalOutcomeLinkedRate(),
                response.getData().getDecisionQualityModelSignalOutcomeLinkedRate(),
                0.0001
        );
        assertEquals(
                expectedKpi.getDecisionQualityReadinessStatus(),
                response.getData().getDecisionQualityReadinessStatus()
        );
        assertEquals(
                expectedKpi.getDecisionQualityReadinessReason(),
                response.getData().getDecisionQualityReadinessReason()
        );
        assertEquals(
                expectedKpi.getDecisionQualityMinSuggestionCount(),
                response.getData().getDecisionQualityMinSuggestionCount()
        );
        assertEquals(
                expectedKpi.getDecisionQualityMaxSyntheticOutcomeRate(),
                response.getData().getDecisionQualityMaxSyntheticOutcomeRate(),
                0.0001
        );
        assertEquals(
                expectedKpi.getDecisionQualitySyntheticOutcomeRate(),
                response.getData().getDecisionQualitySyntheticOutcomeRate(),
                0.0001
        );
        assertEquals(
                expectedKpi.getDecisionQualityOutcomeEvaluatedCount(),
                response.getData().getDecisionQualityOutcomeEvaluatedCount()
        );
        assertEquals(
                expectedKpi.getDecisionQualityOutcomeEvaluationCoverageRate(),
                response.getData().getDecisionQualityOutcomeEvaluationCoverageRate(),
                0.0001
        );
        assertEquals(
                expectedKpi.getDecisionQualityOutcomeEvaluationInvalidCount(),
                response.getData().getDecisionQualityOutcomeEvaluationInvalidCount()
        );
        assertEquals(
                expectedKpi.getDecisionQualityOutcomeEvaluationInvalidRate(),
                response.getData().getDecisionQualityOutcomeEvaluationInvalidRate(),
                0.0001
        );
        assertEquals(
                expectedKpi.getDecisionQualityAvgOutcomeEvaluationLagMs(),
                response.getData().getDecisionQualityAvgOutcomeEvaluationLagMs(),
                0.0001
        );
        assertEquals(
                expectedKpi.getDecisionQualityLatestOutcomeEvaluatedAtMs(),
                response.getData().getDecisionQualityLatestOutcomeEvaluatedAtMs()
        );
        assertEquals(expectedKpi.getDecisionQualityScopeSymbol(), response.getData().getDecisionQualityScopeSymbol());
        assertEquals(
                expectedKpi.getDecisionQualityScopeOutcomeHorizonMinutes(),
                response.getData().getDecisionQualityScopeOutcomeHorizonMinutes()
        );
        assertEquals(
                expectedKpi.getDecisionQualityScopeLookbackHours(),
                response.getData().getDecisionQualityScopeLookbackHours()
        );
        assertEquals(
                expectedKpi.getDecisionQualityScopeWindowAnchor(),
                response.getData().getDecisionQualityScopeWindowAnchor()
        );
        assertTrue(decisionQualitySourceBreakdownQueried.get());
        assertEquals(3, response.getData().getDecisionQualitySourceBreakdown().size());
        assertEquals(
                expectedKpi.getDecisionQualitySourceBreakdown().get(0),
                response.getData().getDecisionQualitySourceBreakdown().get(0)
        );
        assertEquals(
                expectedKpi.getDecisionQualitySourceBreakdown().get(1),
                response.getData().getDecisionQualitySourceBreakdown().get(1)
        );
        assertEquals(
                expectedKpi.getDecisionQualitySourceBreakdown().get(2),
                response.getData().getDecisionQualitySourceBreakdown().get(2)
        );
        assertEquals(3, response.getData().getPaperTradingSignalCount());
        assertEquals(2, response.getData().getPaperTradingRealtimeCount());
        assertEquals(1, response.getData().getPaperTradingManualCount());
        assertEquals(0.6667, response.getData().getPaperTradingRealtimeRate(), 0.0001);
        assertEquals(2, response.getData().getPaperTradingTraceableCount());
        assertEquals(0.6667, response.getData().getPaperTradingTraceableRate(), 0.0001);
        assertEquals(2, response.getData().getPaperTradingOutcomeCount());
        assertEquals(1.85, response.getData().getPaperTradingAvgReturnPct(), 0.0001);
        assertEquals(0.55, response.getData().getPaperTradingAvgMaxDrawdownPct(), 0.0001);
        assertEquals(50.0, response.getData().getPaperTradingAvgWinRatePct(), 0.0001);
        assertEquals(2, response.getData().getPaperTradingDirectionEvaluatedCount());
        assertEquals(1, response.getData().getPaperTradingDirectionHitCount());
        assertEquals(0.5, response.getData().getPaperTradingDirectionHitRate(), 0.0001);
        assertEquals(2, response.getData().getPaperTradingRiskEvaluatedCount());
        assertEquals(1, response.getData().getPaperTradingRiskBreachCount());
        assertEquals(0.5, response.getData().getPaperTradingRiskBreachRate(), 0.0001);
        assertEquals(2.0, response.getData().getPaperTradingRiskBreachThresholdPct(), 0.0001);
        assertEquals("CUMULATIVE_SNAPSHOT", response.getData().getPaperTradingOutcomeMode());
        assertEquals("SNAPSHOT_MAX_DRAWDOWN", response.getData().getPaperTradingRiskMetricType());
        assertTrue(fixedHorizonQueried.get());
        assertEquals(2, response.getData().getPaperTradingFixedHorizonOutcomeCount());
        assertEquals(0.5, response.getData().getPaperTradingFixedHorizonHitRate(), 0.0001);
        assertEquals(12.5, response.getData().getPaperTradingFixedHorizonAvgReturnBps(), 0.0001);
        assertEquals(8.25, response.getData().getPaperTradingFixedHorizonAvgAlignedReturnBps(), 0.0001);
        assertEquals(4.75, response.getData().getPaperTradingFixedHorizonAvgMaeBps(), 0.0001);
        assertEquals("FIXED_HORIZON", response.getData().getPaperTradingFixedHorizonOutcomeMode());
        assertEquals("MAX_ADVERSE_EXCURSION", response.getData().getPaperTradingFixedHorizonRiskMetricType());
        assertKpiStringField(response.getData(), "paperTradingFixedHorizonReadinessStatus", "READY");
        assertKpiStringField(
                response.getData(),
                "paperTradingFixedHorizonReadinessReason",
                "fixed_horizon_samples_available"
        );
    }

    @Test
    void shouldFilterPaperTradingAndDecisionQualityKpiByDecisionContextScope() {
        when(paperTradingPersistenceService.requireAccessibleAccountId("PAPER-1234567890"))
                .thenReturn("paper-1234567890");
        when(paperTradingPersistenceService.requireAccessibleAccountId("paper-1234567890"))
                .thenReturn("paper-1234567890");
        AtomicInteger decisionQualityScopeQueryCount = new AtomicInteger(0);
        AtomicBoolean fixedHorizonScopeQueried = new AtomicBoolean(false);
        when(clickHouseJdbcTemplate.query(anyString(), anyResultSetExtractor(), eq(1L)))
                .thenAnswer(invocation -> {
                    String sql = invocation.getArgument(0);
                    ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    if (sql.contains("cog_feedback_log")
                            || sql.contains("agent_chat_response")
                            || sql.contains("alert_brief_generated")) {
                        when(rs.next()).thenReturn(true);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("ads_decision_quality_horizon_fact")) {
                        assertTrue(sql.contains("symbol = 'BTC-USDT'"));
                        assertTrue(sql.contains("outcome_horizon_minutes = 30"));
                        assertDecisionQualityDimensionFilters(sql);
                        assertTrue(sql.contains(
                                "decision_trigger_ts_ms >= toUnixTimestamp64Milli(now64(3)) - 72 * 3600000"));
                        when(rs.next()).thenReturn(false);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("ads_decision_quality_fact")) {
                        decisionQualityScopeQueryCount.incrementAndGet();
                        assertTrue(sql.contains("symbol = 'BTC-USDT'"));
                        assertTrue(sql.contains("outcome_horizon_minutes = 30"));
                        assertDecisionQualityDimensionFilters(sql);
                        assertTrue(sql.contains("decision_trigger_ts_ms >= toUnixTimestamp64Milli(now64(3)) - 72 * 3600000"));
                        if (sql.contains("GROUP BY decision_source")) {
                            assertTrue(sql.contains("previous_suggestion_count"));
                            assertTrue(sql.contains("previous_outcome_linked_rate"));
                            assertTrue(sql.contains("outcome_linked_rate_delta"));
                            assertTrue(sql.contains("previous_outcome_hit_rate"));
                            assertTrue(sql.contains("outcome_hit_rate_delta"));
                            assertTrue(sql.contains("avg_outcome_aligned_return_bps_delta"));
                            assertTrue(sql.contains("avg_outcome_mae_bps_delta"));
                            assertTrue(sql.contains("decision_trigger_ts_ms < toUnixTimestamp64Milli(now64(3)) - 72 * 3600000"));
                            assertTrue(sql.contains("decision_trigger_ts_ms >= toUnixTimestamp64Milli(now64(3)) - 144 * 3600000"));
                            when(rs.next()).thenReturn(false);
                        } else {
                            when(rs.next()).thenReturn(true);
                        }
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("paper_trading_signal")) {
                        assertTrue(sql.contains("symbol = 'BTC-USDT'"));
                        assertTrue(sql.contains("JSONExtractString(extra_json, 'feedMode') = 'REALTIME'"));
                        assertTrue(sql.contains("JSONExtractString(extra_json, 'signalSource') = 'SYSTEM'"));
                        assertTrue(sql.contains("JSONExtractString(extra_json, 'strategyType') = 'MANUAL'"));
                        assertTrue(sql.contains("JSONExtractString(extra_json, 'interval') = '1m'"));
                        assertTrue(sql.contains("JSONExtractString(extra_json, 'accountId') = 'paper-1234567890'"));
                        when(rs.next()).thenReturn(true);
                        when(rs.getLong("paper_trading_signal_count")).thenReturn(2L);
                        when(rs.getLong("paper_trading_realtime_count")).thenReturn(2L);
                        when(rs.getLong("paper_trading_manual_count")).thenReturn(0L);
                        when(rs.getDouble("paper_trading_realtime_rate")).thenReturn(1.0);
                        when(rs.getLong("paper_trading_traceable_count")).thenReturn(2L);
                        when(rs.getDouble("paper_trading_traceable_rate")).thenReturn(1.0);
                        when(rs.getLong("paper_trading_outcome_count")).thenReturn(1L);
                        when(rs.getDouble("paper_trading_avg_return_pct")).thenReturn(1.2);
                        when(rs.getDouble("paper_trading_avg_max_drawdown_pct")).thenReturn(0.3);
                        when(rs.getDouble("paper_trading_avg_win_rate_pct")).thenReturn(0.0);
                        when(rs.getLong("paper_trading_direction_evaluated_count")).thenReturn(1L);
                        when(rs.getLong("paper_trading_direction_hit_count")).thenReturn(1L);
                        when(rs.getDouble("paper_trading_direction_hit_rate")).thenReturn(1.0);
                        when(rs.getLong("paper_trading_risk_evaluated_count")).thenReturn(1L);
                        when(rs.getLong("paper_trading_risk_breach_count")).thenReturn(0L);
                        when(rs.getDouble("paper_trading_risk_breach_rate")).thenReturn(0.0);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("ads_paper_trading_fixed_horizon_outcome_1m")) {
                        fixedHorizonScopeQueried.set(true);
                        assertTrue(sql.contains("symbol = 'BTC-USDT'"));
                        assertTrue(sql.contains("feed_mode = 'REALTIME'"));
                        assertTrue(sql.contains("signal_source = 'SYSTEM'"));
                        assertTrue(sql.contains("strategy_type = 'MANUAL'"));
                        assertTrue(sql.contains("timeframe = '1m'"));
                        assertTrue(sql.contains("account_id = 'paper-1234567890'"));
                        when(rs.next()).thenReturn(true);
                        when(rs.getLong("paper_trading_fixed_horizon_outcome_count")).thenReturn(1L);
                        when(rs.getDouble("paper_trading_fixed_horizon_hit_rate")).thenReturn(1.0);
                        when(rs.getDouble("paper_trading_fixed_horizon_avg_return_bps")).thenReturn(6.0);
                        when(rs.getDouble("paper_trading_fixed_horizon_avg_aligned_return_bps")).thenReturn(6.0);
                        when(rs.getDouble("paper_trading_fixed_horizon_avg_mae_bps")).thenReturn(2.0);
                        return extractor.extractData(rs);
                    }
                    fail("Unexpected KPI SQL: " + sql);
                    return null;
                });

        ApiResponse<CognitionKpiResponse> response = controller.getKpiReport(
                "btc-usdt",
                "realtime",
                "system",
                "manual",
                "1m",
                " PAPER-1234567890 ",
                "30",
                "72",
                null,
                "system",
                "manual",
                "1m",
                "paper-1234567890"
        );

        assertEquals(200, response.getCode());
        assertEquals(2, response.getData().getPaperTradingSignalCount());
        assertEquals(1.0, response.getData().getPaperTradingRealtimeRate(), 0.0001);
        assertEquals(2, response.getData().getPaperTradingTraceableCount());
        assertEquals(1.0, response.getData().getPaperTradingTraceableRate(), 0.0001);
        assertEquals(1, response.getData().getPaperTradingDirectionHitCount());
        assertEquals(0, response.getData().getPaperTradingRiskBreachCount());
        assertEquals("BTC-USDT", response.getData().getPaperTradingScopeSymbol());
        assertEquals("BTC-USDT", response.getData().getDecisionQualityScopeSymbol());
        assertEquals("30", response.getData().getDecisionQualityScopeOutcomeHorizonMinutes());
        assertEquals("72", response.getData().getDecisionQualityScopeLookbackHours());
        assertEquals("DECISION_TRIGGER_TS_MS", response.getData().getDecisionQualityScopeWindowAnchor());
        assertEquals("system", response.getData().getDecisionQualityScopeSignalSource());
        assertEquals("manual", response.getData().getDecisionQualityScopeStrategyType());
        assertEquals("1m", response.getData().getDecisionQualityScopeInterval());
        assertEquals("paper-1234567890", response.getData().getDecisionQualityScopeAccountId());
        assertEquals("REALTIME", response.getData().getPaperTradingScopeFeedMode());
        assertEquals("SYSTEM", response.getData().getPaperTradingScopeSignalSource());
        assertEquals("MANUAL", response.getData().getPaperTradingScopeStrategyType());
        assertEquals("1m", response.getData().getPaperTradingScopeInterval());
        assertEquals("paper-1234567890", response.getData().getPaperTradingScopeAccountId());
        assertEquals("CUMULATIVE_SNAPSHOT", response.getData().getPaperTradingOutcomeMode());
        assertEquals("SNAPSHOT_MAX_DRAWDOWN", response.getData().getPaperTradingRiskMetricType());
        assertEquals(2, decisionQualityScopeQueryCount.get());
        assertTrue(fixedHorizonScopeQueried.get());
        assertEquals(1, response.getData().getPaperTradingFixedHorizonOutcomeCount());
        assertEquals(1.0, response.getData().getPaperTradingFixedHorizonHitRate(), 0.0001);
        assertEquals(6.0, response.getData().getPaperTradingFixedHorizonAvgAlignedReturnBps(), 0.0001);
    }

    @Test
    void shouldFilterDecisionQualityKpiByOutcomeEvaluationWindowAnchor() {
        AtomicInteger decisionQualityScopeQueryCount = new AtomicInteger(0);
        when(clickHouseJdbcTemplate.query(anyString(), anyResultSetExtractor(), eq(1L)))
                .thenAnswer(invocation -> {
                    String sql = invocation.getArgument(0);
                    ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    if (sql.contains("cog_feedback_log")
                            || sql.contains("agent_chat_response")
                            || sql.contains("alert_brief_generated")
                            || sql.contains("paper_trading_signal")
                            || sql.contains("ads_paper_trading_fixed_horizon_outcome_1m")) {
                        when(rs.next()).thenReturn(false);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("ads_decision_quality_horizon_fact")) {
                        assertTrue(sql.contains("symbol = 'BTC-USDT'"));
                        assertTrue(sql.contains("outcome_horizon_minutes = 30"));
                        assertTrue(sql.contains("isNotNull(outcome_evaluated_at_ms)"));
                        assertFalse(sql.contains(
                                "decision_trigger_ts_ms >= toUnixTimestamp64Milli(now64(3)) - 72 * 3600000"));
                        assertNoDecisionQualityDimensionFilters(sql);
                        when(rs.next()).thenReturn(false);
                        return extractor.extractData(rs);
                    }
                    if (sql.contains("ads_decision_quality_fact")) {
                        decisionQualityScopeQueryCount.incrementAndGet();
                        assertTrue(sql.contains("symbol = 'BTC-USDT'"));
                        assertTrue(sql.contains("outcome_horizon_minutes = 30"));
                        assertTrue(sql.contains("isNotNull(outcome_evaluated_at_ms)"));
                        assertTrue(sql.contains(
                                "outcome_evaluated_at_ms >= toUnixTimestamp64Milli(now64(3)) - 72 * 3600000"
                        ));
                        assertFalse(sql.contains(
                                "decision_trigger_ts_ms >= toUnixTimestamp64Milli(now64(3)) - 72 * 3600000"
                        ));
                        assertNoDecisionQualityDimensionFilters(sql);
                        if (sql.contains("GROUP BY decision_source")) {
                            assertTrue(sql.contains(
                                    "outcome_evaluated_at_ms < toUnixTimestamp64Milli(now64(3)) - 72 * 3600000"
                            ));
                            assertTrue(sql.contains(
                                    "outcome_evaluated_at_ms >= toUnixTimestamp64Milli(now64(3)) - 144 * 3600000"
                            ));
                        }
                        when(rs.next()).thenReturn(false);
                        return extractor.extractData(rs);
                    }
                    fail("Unexpected KPI SQL: " + sql);
                    return null;
                });

        ApiResponse<CognitionKpiResponse> response = controller.getKpiReport(
                "btc-usdt",
                null,
                null,
                null,
                null,
                null,
                "30",
                "72",
                "outcome_evaluated_at_ms",
                "bad source'",
                "bad/type",
                "1 minute",
                null
        );

        assertEquals(200, response.getCode());
        assertEquals("BTC-USDT", response.getData().getDecisionQualityScopeSymbol());
        assertEquals("30", response.getData().getDecisionQualityScopeOutcomeHorizonMinutes());
        assertEquals("72", response.getData().getDecisionQualityScopeLookbackHours());
        assertEquals("OUTCOME_EVALUATED_AT_MS", response.getData().getDecisionQualityScopeWindowAnchor());
        assertEquals("ALL", response.getData().getDecisionQualityScopeSignalSource());
        assertEquals("ALL", response.getData().getDecisionQualityScopeStrategyType());
        assertEquals("ALL", response.getData().getDecisionQualityScopeInterval());
        assertEquals("ALL", response.getData().getDecisionQualityScopeAccountId());
        assertEquals(2, decisionQualityScopeQueryCount.get());
    }

    @Test
    void shouldKeepObservedKpisWhenTheOptionalPaperTradingHorizonReadFails() throws Exception {
        when(clickHouseJdbcTemplate.query(anyString(), anyResultSetExtractor(), eq(1L)))
                .thenAnswer(invocation -> {
                    String sql = invocation.getArgument(0);
                    assertFalse(sql.contains("cog_feedback_log") && sql.contains("cog_kpi_event"),
                            "feedback KPI must use its own table");
                    if (sql.contains("ads_paper_trading_fixed_horizon_outcome_1m")) {
                        throw new DataAccessResourceFailureException("fixed horizon read model unavailable");
                    }
                    ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    if (sql.contains("cog_feedback_log")) {
                        when(rs.next()).thenReturn(true);
                        when(rs.getLong("total_decisions")).thenReturn(10L);
                    }
                    if (sql.contains("paper_trading_signal_count")) {
                        when(rs.next()).thenReturn(true);
                        when(rs.getLong("paper_trading_signal_count")).thenReturn(3L);
                    }
                    return extractor.extractData(rs);
                });

        MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build()
                .perform(get("/api/cognition/kpi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalDecisions").value(10))
                .andExpect(jsonPath("$.data.paperTradingSignalCount").value(3))
                .andExpect(jsonPath("$.data.paperTradingFixedHorizonReadinessStatus").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.paperTradingFixedHorizonReadinessReason")
                        .value("fixed_horizon_read_model_unavailable"));
    }

    @ParameterizedTest
    @CsvSource({"paperTradingAccountId", "decisionQualityAccountId"})
    void shouldRejectUnavailableAccountBeforeAnyKpiRead(String filter) throws Exception {
        when(paperTradingPersistenceService.requireAccessibleAccountId("private-account"))
                .thenThrow(new BusinessException(BizCode.BACKTEST_RUN_NOT_FOUND, "paper trading account not found"));

        MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build()
                .perform(get("/api/cognition/kpi").param(filter, "private-account"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40002))
                .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(clickHouseJdbcTemplate);
    }

    @ParameterizedTest
    @CsvSource({
            "paperTradingAccountId, ' '",
            "paperTradingAccountId, 'account id'",
            "decisionQualityAccountId, ''",
            "decisionQualityAccountId, 'account id'"
    })
    void shouldRejectMalformedAccountFilterWithoutBroadeningScope(String filter, String invalid) throws Exception {
        MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build()
                .perform(get("/api/cognition/kpi").param(filter, invalid))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(paperTradingPersistenceService, clickHouseJdbcTemplate);
    }

    @Test
    void shouldReturnConfirmedEmptyKpiOnSuccessfulReads() throws Exception {
        when(clickHouseJdbcTemplate.query(anyString(), anyResultSetExtractor(), eq(1L)))
                .thenAnswer(invocation -> {
                    ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    return extractor.extractData(mock(ResultSet.class));
                });

        MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build()
                .perform(get("/api/cognition/kpi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalDecisions").value(0))
                .andExpect(jsonPath("$.data.agentChatCount").value(0))
                .andExpect(jsonPath("$.data.alertBriefCount").value(0))
                .andExpect(jsonPath("$.data.decisionQualityFactCount").value(0))
                .andExpect(jsonPath("$.data.decisionQualitySourceBreakdown").isEmpty())
                .andExpect(jsonPath("$.data.decisionQualityHorizonBreakdown").isEmpty())
                .andExpect(jsonPath("$.data.paperTradingSignalCount").value(0))
                .andExpect(jsonPath("$.data.paperTradingFixedHorizonReadinessStatus").value("NO_SAMPLE"));
    }

    @ParameterizedTest
    @CsvSource({
            "cog_feedback_log, 503, queryFeedbackKpi",
            "agent_chat_response, 504, queryAgentChatKpi",
            "alert_brief_generated, 503, queryAlertBriefKpi",
            "decision_quality_fact_count, 503, queryDecisionQualityFactKpi",
            "GROUP BY decision_source, 504, queryDecisionQualitySourceKpi",
            "ads_decision_quality_horizon_fact, 503, queryDecisionQualityHorizonKpi",
            "paper_trading_signal_count, 500, queryPaperTradingCumulativeKpi"
    })
    void shouldExposeKpiQueryFailureWithoutPublishingUntrustedData(
            String sqlMarker, int httpStatus, String operation) {
        String sensitiveFailure =
                "SELECT * FROM decision_quality WHERE token='must-not-log' AND payload='{secret}'";
        RuntimeException queryFailure = switch (httpStatus) {
            case 503 -> new DataAccessResourceFailureException(sensitiveFailure);
            case 504 -> new QueryTimeoutException(sensitiveFailure);
            default -> new RuntimeException(sensitiveFailure);
        };
        when(clickHouseJdbcTemplate.query(anyString(), anyResultSetExtractor(), eq(1L)))
                .thenAnswer(invocation -> {
                    String sql = invocation.getArgument(0);
                    if (sql.contains(sqlMarker)) {
                        throw queryFailure;
                    }
                    ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    return extractor.extractData(mock(ResultSet.class));
                });

        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String logs = captureControllerLogs(() -> assertDoesNotThrow(() -> {
            var result = mvc.perform(get("/api/cognition/kpi"))
                    .andExpect(status().is(httpStatus))
                    .andExpect(jsonPath("$.code").value(httpStatus))
                    .andExpect(jsonPath("$.data").doesNotExist())
                    .andExpect(content().string(not(containsString("must-not-log"))))
                    .andReturn();
            var failure = assertInstanceOf(ClickHouseQueryException.class, result.getResolvedException());
            assertEquals(operation, failure.getSqlKey());
        }));
        assertFalse(logs.contains("must-not-log"));
        assertFalse(logs.contains("SELECT *"));
        assertTrue(logs.contains(queryFailure.getClass().getSimpleName()));
    }

    @Test
    void shouldDiagnoseDqAnomaliesWithLlm() {
        // Given
        DqDiagnoseRequest request = new DqDiagnoseRequest();
        request.setSymbol("BTC-USDT");
        request.setSource("binance");
        request.setEventTime(1_710_000_000_000L);
        request.setTotalCount(100);
        request.setClockSkewCount(10);
        request.setAvgDqScore(0.85);

        DqDiagnoseResponse sidecarResponse = new DqDiagnoseResponse();
        sidecarResponse.setCause("clock_skew");
        sidecarResponse.setConfidence(0.95f);
        sidecarResponse.setSuggestedAction("throttle");
        sidecarResponse.setReason("Sidecar clock skew diagnosis");
        sidecarResponse.setExecutionPath("SIDECAR");
        when(cognitionSidecarGateway.post(
                eq("/api/cognition/dq/diagnose"),
                any(DqDiagnoseRequest.class),
                eq(DqDiagnoseResponse.class))).thenReturn(sidecarResponse);

        // When
        ApiResponse<DqDiagnoseResponse> response = controller.diagnoseDqAnomalies(request);

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals("clock_skew", response.getData().getCause());
        assertEquals(0.95f, response.getData().getConfidence(), 0.001);
        assertEquals("throttle", response.getData().getSuggestedAction());
        assertEquals("Sidecar clock skew diagnosis", response.getData().getReason());
    }

    @Test
    void sidecarUnavailableDoesNotProduceASuccessfulJavaDiagnosis() {
        // Given
        DqDiagnoseRequest request = new DqDiagnoseRequest();
        request.setSymbol("BTC-USDT");
        request.setSource("binance");
        request.setEventTime(1_710_000_000_000L);
        request.setTotalCount(100);
        request.setClockSkewCount(10);
        request.setLatencySpikeCount(2);
        request.setSeqGapCount(0);
        request.setAvgDqScore(0.85);

        // 侧车故障应诚实失败，日志不包含上游消息。
        when(cognitionSidecarGateway.post(
                eq("/api/cognition/dq/diagnose"),
                any(DqDiagnoseRequest.class),
                eq(DqDiagnoseResponse.class))).thenThrow(new RuntimeException(
                "authorization token='must-not-log' payload='{secret}'"));

        // When
        String logs = captureControllerLogs(() -> {
            var failure = assertThrows(CognitionDiagnosisException.class, () -> controller.diagnoseDqAnomalies(request));
            assertEquals(CognitionDiagnosisException.Failure.UNAVAILABLE, failure.failure());
        });

        assertFalse(logs.contains("must-not-log"));
        assertFalse(logs.contains("payload='{secret}'"));
        assertTrue(logs.contains("RuntimeException"));
    }

    @Test
    void diagnoseOps_手动触发故障诊断测试() {
        // Given
        CognitionController.OpsDiagnoseRequest request = new CognitionController.OpsDiagnoseRequest();
        request.setServiceName("crypto-api-service");
        request.setErrorMessage("NullPointerException");
        request.setStackTrace("java.lang.NullPointerException\n\tat com.crypto.api.controller.CognitionController.diagnoseOps");

        OpsCopilotService.DiagnosisResult mockResult = OpsCopilotService.DiagnosisResult.builder()
                .cause("NullPointerException in diagnoseOps")
                .confidence(0.98f)
                .suggestedAction("CHECK_CODE")
                .remediationSteps(List.of("Check line 520", "Add non-null check"))
                .build();
        when(opsCopilotService.diagnose(anyString(), anyString(), anyString())).thenReturn(mockResult);

        // When
        ApiResponse<OpsCopilotService.DiagnosisResult> response = controller.diagnoseOps(request);

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals("NullPointerException in diagnoseOps", response.getData().cause());
        assertEquals(0.98f, response.getData().confidence());
        assertEquals("CHECK_CODE", response.getData().suggestedAction());
        assertEquals(2, response.getData().remediationSteps().size());
        // 控制器不捏造 Java 降级；执行路径由已验证的诊断结果和服务指标披露。
        assertNoFallbackMetadata(response);
    }

    @Test
    void getScalingSuggestions_Flink弹性扩缩容建议测试() {
        // Given
        CognitionController.ScalingSuggestionsRequest request = new CognitionController.ScalingSuggestionsRequest();
        FlinkScalingAdvisor.ScalingMetrics metrics = new FlinkScalingAdvisor.ScalingMetrics();
        metrics.setCurrentLag(25000L);
        metrics.setIngestionRate(5000.0);
        metrics.setCpuUsage(75.0);
        
        request.setMetrics(metrics);
        request.setEvents(List.of());
        request.setCurrentParallelism(4);
        request.setSlotsPerTaskManager(2);

        FlinkScalingAdvisor.ScalingSuggestion suggestion = FlinkScalingAdvisor.ScalingSuggestion.builder()
                .currentParallelism(4)
                .recommendedParallelism(8)
                .recommendedSlotsPerTaskManager(2)
                .reason("Kafka lag is extremely high and influx rate exceeds current processing capacity.")
                .predictionPeakRate(5000.0)
                .triggerTime(LocalDateTime.now())
                .build();
        
        when(flinkScalingAdvisor.suggestScaling(any(), any(), anyInt(), anyInt())).thenReturn(suggestion);

        // When
        ApiResponse<FlinkScalingAdvisor.ScalingSuggestion> response = controller.getScalingSuggestions(request);

        // Then
        assertEquals(200, response.getCode());
        assertNotNull(response.getData());
        assertEquals(8, response.getData().getRecommendedParallelism());
        assertEquals(2, response.getData().getRecommendedSlotsPerTaskManager());
        assertTrue(response.getData().getReason().contains("Kafka lag"));
    }

    @Test
    void generateMonthlyReport_手动触发生成月度报告测试() {
        // Given
        Long userId = 1001L;
        int year = 2026;
        int month = 5;
        String mockReport = "# 2026-05 个人复盘报告\n- 触发预警：5次\n- 胜率：60%";

        var principal = new DecisionPrincipal(1L, userId);
        when(monthlyReviewService.generateMonthlyReport(principal, year, month)).thenReturn(mockReport);

        // When
        ApiResponse<String> response = controller.generateMonthlyReport(year, month);

        // Then
        assertEquals(200, response.getCode());
        assertEquals(mockReport, response.getData());
        assertNoFallbackMetadata(response);
        verify(monthlyReviewService, times(1)).generateMonthlyReport(principal, year, month);
    }

    private static void assertNoFallbackMetadata(ApiResponse<?> response) {
        assertNull(response.getSource(), "Java-only 路由不应声明跨运行时 source");
        assertNull(response.getFallbackReason(), "Java-only 路由不应声明 fallbackReason");
    }

    private static void assertDecisionQualityDimensionFilters(String sql) {
        assertTrue(sql.contains("lowerUTF8(signal_source) = lowerUTF8('system')"));
        assertTrue(sql.contains("lowerUTF8(strategy_type) = lowerUTF8('manual')"));
        assertTrue(sql.contains("lowerUTF8(timeframe) = lowerUTF8('1m')"));
        assertTrue(sql.contains("lowerUTF8(account_id) = lowerUTF8('paper-1234567890')"));
    }

    private static void assertNoDecisionQualityDimensionFilters(String sql) {
        assertFalse(sql.contains("lowerUTF8(signal_source)"));
        assertFalse(sql.contains("lowerUTF8(strategy_type)"));
        assertFalse(sql.contains("lowerUTF8(timeframe)"));
        assertFalse(sql.contains("lowerUTF8(account_id)"));
    }

    private static void assertKpiStringField(CognitionKpiResponse response, String fieldName, String expected) {
        try {
            var field = CognitionKpiResponse.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            assertEquals(expected, field.get(response));
        } catch (NoSuchFieldException e) {
            fail("Missing CognitionKpiResponse field: " + fieldName);
        } catch (IllegalAccessException e) {
            fail("Cannot access CognitionKpiResponse field: " + fieldName);
        }
    }

    private static String captureControllerLogs(Runnable action) {
        List<Logger> loggers = List.of(
                (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class),
                (Logger) LoggerFactory.getLogger(CognitionController.class),
                (Logger) LoggerFactory.getLogger(CognitionKpiQueryService.class),
                (Logger) LoggerFactory.getLogger(FeedbackKpiQuery.class),
                (Logger) LoggerFactory.getLogger(AgentExperienceKpiQuery.class),
                (Logger) LoggerFactory.getLogger(DecisionQualityKpiQuery.class),
                (Logger) LoggerFactory.getLogger(PaperTradingKpiQuery.class),
                (Logger) LoggerFactory.getLogger(DqDiagnosisService.class));
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        loggers.forEach(logger -> logger.addAppender(appender));
        try {
            action.run();
            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
            }
            return logs.toString();
        } finally {
            loggers.forEach(logger -> logger.detachAppender(appender));
            appender.stop();
        }
    }

}
