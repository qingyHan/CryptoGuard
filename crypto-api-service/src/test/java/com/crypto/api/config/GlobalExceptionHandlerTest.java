package com.crypto.api.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.common.exception.DataValidationException;
import com.crypto.common.exception.InvalidRequestParameterException;
import com.crypto.cognition.cep.CepCompilationException;
import com.crypto.cognition.diagnostics.CognitionDiagnosisException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import com.crypto.api.security.RevocationStoreUnavailableException;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("GlobalExceptionHandler")
class GlobalExceptionHandlerTest {

    private GlobalExceptionHandler handler;

    @BeforeEach
    void setUp() {
        handler = new GlobalExceptionHandler();
    }

    @Test
    void unusableAsyncResponseDoesNotAttemptToWriteAnotherBody() throws Exception {
        try (var application = new StaticApplicationContext()) {
            application.registerSingleton("globalExceptionHandler", GlobalExceptionHandler.class);
            application.refresh();
            var resolver = new ExceptionHandlerExceptionResolver();
            resolver.setApplicationContext(application);
            resolver.afterPropertiesSet();
            var response = new MockHttpServletResponse();
            response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
            var body = "event: accepted\ndata: {}\n\n";
            response.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            response.flushBuffer();

            var handled = resolver.resolveException(new MockHttpServletRequest(), response, null,
                    new AsyncRequestNotUsableException("synthetic async output failure"));

            assertNotNull(handled);
            assertTrue(handled.isEmpty());
            assertEquals(200, response.getStatus());
            assertEquals(body, response.getContentAsString());
        }
    }

    @ParameterizedTest
    @EnumSource(CognitionDiagnosisException.Failure.class)
    void diagnosisFailurePreservesPublicStatusWithoutLeakingUpstreamDetails(CognitionDiagnosisException.Failure failure) {
        var exception = new CognitionDiagnosisException(failure, new RuntimeException("synthetic-private-upstream"));
        var response = handler.handleCognitionDiagnosis(exception);
        boolean inputRejected = failure == CognitionDiagnosisException.Failure.INPUT_REJECTED;
        assertEquals(inputRejected ? 400 : 503, response.getStatusCode().value());
        var body = Objects.requireNonNull(response.getBody());
        assertEquals(inputRejected ? BizCode.INVALID_PARAMETER.getCode() : BizCode.SERVICE_UNAVAILABLE.getCode(), body.getCode());
        assertFalse(body.getMessage().contains("synthetic-private-upstream"));
    }

    @ParameterizedTest
    @EnumSource(CepCompilationException.Failure.class)
    void cepFailuresKeepStableStatusAndDoNotExposeUpstreamCause(CepCompilationException.Failure failure) {
        var exception = new CepCompilationException(failure, new RuntimeException("synthetic-private-upstream"));
        var response = handler.handleCepCompilation(exception);
        boolean invalidInput = failure == CepCompilationException.Failure.INPUT_REJECTED;
        assertEquals(invalidInput ? 400 : 503, response.getStatusCode().value());
        var body = Objects.requireNonNull(response.getBody());
        assertEquals(invalidInput ? BizCode.INVALID_PARAMETER.getCode() : BizCode.SERVICE_UNAVAILABLE.getCode(), body.getCode());
        assertEquals(exception.getMessage(), body.getMessage());
        assertFalse(body.getMessage().contains("synthetic-private-upstream"));
    }

    // ─── Bean Validation ─────────────────────────────────────────────────────

    @Test
    @DisplayName("@Valid 校验失败 → 400，字段错误拼接")
    void handleValidation_returnsFieldErrors() {
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        BindingResult bindingResult = mock(BindingResult.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);
        when(bindingResult.getFieldErrors()).thenReturn(List.of(
                new FieldError("obj", "name", "不能为空"),
                new FieldError("obj", "email", "格式不正确")));

        ResponseEntity<ApiResponse<Void>> response = handler.handleValidation(ex);

        assertEquals(400, response.getStatusCode().value());
        var body = Objects.requireNonNull(response.getBody());
        assertEquals(400, body.getCode());
        assertTrue(body.getMessage().contains("name: 不能为空"));
        assertTrue(body.getMessage().contains("email: 格式不正确"));
    }

    @Test
    @DisplayName("N-08 日期时间解析失败 → 400（此前未映射，落到 500），提示无法解析的值")
    void handleDateTimeParse_returnsBadRequest() {
        ResponseEntity<ApiResponse<Void>> response = handler.handleDateTimeParse(
                new java.time.format.DateTimeParseException("Text 'bad' could not be parsed", "bad", 0));

        assertEquals(400, response.getStatusCode().value());
        var body = Objects.requireNonNull(response.getBody());
        assertEquals(400, body.getCode());
        assertTrue(body.getMessage().contains("bad"));
    }

    @Test
    @DisplayName("参数类型不匹配 → 400，提示参数名和期望类型")
    void handleTypeMismatch_returnsBadRequest() {
        MethodArgumentTypeMismatchException ex = mock(MethodArgumentTypeMismatchException.class);
        when(ex.getName()).thenReturn("id");
        when(ex.getRequiredType()).thenAnswer(inv -> Long.class);

        ResponseEntity<ApiResponse<Void>> response = handler.handleTypeMismatch(ex);

        assertEquals(400, response.getStatusCode().value());
        assertTrue(Objects.requireNonNull(response.getBody()).getMessage().contains("id"));
    }

    @Test
    @DisplayName("缺少必需请求参数 → 400")
    void handleMissingParam_returnsBadRequest() throws Exception {
        MissingServletRequestParameterException ex =
                new MissingServletRequestParameterException("symbol", "String");

        ResponseEntity<ApiResponse<Void>> response = handler.handleMissingParam(ex);

        assertEquals(400, response.getStatusCode().value());
        assertTrue(Objects.requireNonNull(response.getBody()).getMessage().contains("symbol"));
    }

    @Test
    @DisplayName("请求体 JSON 无法解析 → 400，不暴露内部堆栈")
    void handleNotReadable_returnsBadRequest() {
        HttpMessageNotReadableException ex = mock(HttpMessageNotReadableException.class);
        when(ex.getMessage()).thenReturn("internal parser error");

        ResponseEntity<ApiResponse<Void>> response = handler.handleNotReadable(ex);

        assertEquals(400, response.getStatusCode().value());
        assertFalse(Objects.requireNonNull(response.getBody()).getMessage().contains("internal"));
    }

    @Test
    void handleNotReadableShouldNotLogSensitiveParserMessage() {
        HttpMessageNotReadableException ex = mock(HttpMessageNotReadableException.class);
        when(ex.getMessage()).thenReturn(
                "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'");

        String logText = captureGlobalExceptionHandlerLogs(() -> handler.handleNotReadable(ex));

        assertNoSensitivePayloadLogged(logText);
        assertTrue(logText.contains("HttpMessageNotReadableException"));
    }

    // ─── HTTP 协议层 ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("不支持的 HTTP 方法 → 405")
    void handleMethodNotSupported_returns405() {
        HttpRequestMethodNotSupportedException ex =
                new HttpRequestMethodNotSupportedException("DELETE", List.of("GET", "POST"));

        ResponseEntity<ApiResponse<Void>> response = handler.handleMethodNotSupported(ex);

        assertEquals(405, response.getStatusCode().value());
        assertTrue(Objects.requireNonNull(response.getBody()).getMessage().contains("DELETE"));
    }

    @Test
    @DisplayName("不支持的 Content-Type → 415")
    void handleMediaTypeNotSupported_returns415() {
        HttpMediaTypeNotSupportedException ex =
                new HttpMediaTypeNotSupportedException(MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON));

        ResponseEntity<ApiResponse<Void>> response = handler.handleMediaTypeNotSupported(ex);

        assertEquals(415, response.getStatusCode().value());
    }

    // ─── 安全 ─────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("AccessDeniedException → 403，不暴露内部消息")
    void handleAccessDenied_returns403() {
        AccessDeniedException ex = new AccessDeniedException("Access is denied");

        ResponseEntity<ApiResponse<Void>> response = handler.handleAccessDenied(ex);

        assertEquals(403, response.getStatusCode().value());
        assertFalse(Objects.requireNonNull(response.getBody()).getMessage().contains("Access is denied"));
    }

    @Test
    void handleAccessDeniedShouldNotLogSensitiveExceptionMessage() {
        String logText = captureGlobalExceptionHandlerLogs(() ->
                handler.handleAccessDenied(new AccessDeniedException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                )));

        assertNoSensitivePayloadLogged(logText);
        assertTrue(logText.contains("AccessDeniedException"));
    }

    @Test
    @DisplayName("AuthenticationException → 401")
    void handleAuthentication_returns401() {
        InsufficientAuthenticationException ex = new InsufficientAuthenticationException("token expired");

        ResponseEntity<ApiResponse<Void>> response = handler.handleAuthentication(ex);

        assertEquals(401, response.getStatusCode().value());
    }

    @Test
    void handleAuthenticationShouldNotLogSensitiveExceptionMessage() {
        String logText = captureGlobalExceptionHandlerLogs(() ->
                handler.handleAuthentication(new InsufficientAuthenticationException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                )));

        assertNoSensitivePayloadLogged(logText);
        assertTrue(logText.contains("InsufficientAuthenticationException"));
    }

    // ─── 业务异常 ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("BusinessException 携带 BizCode → 返回对应 HTTP 状态码和 bizCode")
    void handleBusiness_returnsCorrectStatusAndCode() {
        BusinessException ex = new BusinessException(BizCode.SYMBOL_NOT_FOUND, "BTC-USDT not found");

        ResponseEntity<ApiResponse<Void>> response = handler.handleBusiness(ex);

        assertEquals(HttpStatus.NOT_FOUND.value(), response.getStatusCode().value());
        assertEquals(BizCode.SYMBOL_NOT_FOUND.getCode(),
                Objects.requireNonNull(response.getBody()).getCode());
    }

    @Test
    @DisplayName("BusinessException.notFound() 工厂方法 → 404")
    void handleBusiness_notFound_factory() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleBusiness(BusinessException.notFound("策略"));

        assertEquals(404, response.getStatusCode().value());
        assertTrue(Objects.requireNonNull(response.getBody()).getMessage().contains("策略"));
    }

    @Test
    @DisplayName("BusinessException.forbidden() 工厂方法 → 403")
    void handleBusiness_forbidden_factory() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleBusiness(BusinessException.forbidden("删除他人回测"));

        assertEquals(403, response.getStatusCode().value());
    }

    @Test
    void handleBusinessShouldNotLogSensitiveMessageButKeepResponseMessage() {
        String message = "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'";
        AtomicReference<ResponseEntity<ApiResponse<Void>>> responseRef = new AtomicReference<>();

        String logText = captureGlobalExceptionHandlerLogs(() ->
                responseRef.set(handler.handleBusiness(new BusinessException(
                        BizCode.INVALID_PARAMETER, message))));

        assertEquals(message, Objects.requireNonNull(responseRef.get().getBody()).getMessage());
        assertNoSensitivePayloadLogged(logText);
        assertTrue(logText.contains(String.valueOf(BizCode.INVALID_PARAMETER.getCode())));
        assertTrue(logText.contains("BusinessException"));
    }

    // ─── 原有兼容测试 ─────────────────────────────────────────────────────────

    @Test
    void handleDataValidationShouldNotLogSensitiveMessageButKeepResponseMessage() {
        String message = "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'";
        AtomicReference<ResponseEntity<ApiResponse<Void>>> responseRef = new AtomicReference<>();

        String logText = captureGlobalExceptionHandlerLogs(() ->
                responseRef.set(handler.handleDataValidation(new DataValidationException(message))));

        assertEquals(message, Objects.requireNonNull(responseRef.get().getBody()).getMessage());
        assertNoSensitivePayloadLogged(logText);
        assertTrue(logText.contains("DataValidationException"));
    }

    @Test
    @DisplayName("已确认的无效参数返回通用 400")
    void handleInvalidRequestParameterReturnsBadRequest() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleInvalidRequestParameter(new InvalidRequestParameterException("内部校验原因"));

        assertEquals(400, response.getStatusCode().value());
        assertEquals(400, Objects.requireNonNull(response.getBody()).getCode());
        assertEquals("请求参数不合法", response.getBody().getMessage());
    }

    @Test
    void unknownIllegalArgumentExceptionDoesNotExposeSensitiveMessageInLogsOrResponse() {
        String message = "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'";
        AtomicReference<ResponseEntity<ApiResponse<Void>>> responseRef = new AtomicReference<>();

        String logText = captureGlobalExceptionHandlerLogs(() ->
                responseRef.set(handler.handleException(new IllegalArgumentException(message))));

        assertEquals(500, responseRef.get().getStatusCode().value());
        assertEquals("服务器内部错误，请稍后重试", Objects.requireNonNull(responseRef.get().getBody()).getMessage());
        assertNoSensitivePayloadLogged(logText);
        assertTrue(logText.contains("IllegalArgumentException"));
    }

    @Test
    @DisplayName("NullPointerException → 500，不暴露内部细节")
    void handleNullPointer_returnsGenericMessage() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleNullPointer(new NullPointerException("internal detail should be hidden"));

        assertEquals(500, response.getStatusCode().value());
        assertFalse(Objects.requireNonNull(response.getBody()).getMessage().contains("internal"));
    }

    @Test
    @DisplayName("未处理异常兜底 → 500，不暴露内部细节")
    void handleException_returnsGenericMessage() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleException(new RuntimeException("sensitive stack trace info"));

        assertEquals(500, response.getStatusCode().value());
        assertFalse(Objects.requireNonNull(response.getBody()).getMessage().contains("sensitive"));
    }

    @Test
    void handleNullPointerShouldNotLogSensitiveExceptionMessage() {
        String logText = captureGlobalExceptionHandlerLogs(() ->
                handler.handleNullPointer(new NullPointerException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                )));

        assertNoSensitivePayloadLogged(logText);
        assertTrue(logText.contains("NullPointerException"));
    }

    @Test
    void handleExceptionShouldNotLogSensitiveExceptionMessage() {
        String logText = captureGlobalExceptionHandlerLogs(() ->
                handler.handleException(new RuntimeException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                )));

        assertNoSensitivePayloadLogged(logText);
        assertTrue(logText.contains("RuntimeException"));
    }

    @Test
    void handleDataAccessUnavailableShouldNotLogSensitiveExceptionMessage() {
        String logText = captureGlobalExceptionHandlerLogs(() ->
                handler.handleDataAccessUnavailable(new DataAccessResourceFailureException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                )));

        assertNoSensitivePayloadLogged(logText);
        assertTrue(logText.contains("DataAccessResourceFailureException"));
    }

    @Test
    void handleTimeoutShouldNotLogSensitiveExceptionMessage() {
        String logText = captureGlobalExceptionHandlerLogs(() ->
                handler.handleTimeout(new QueryTimeoutException(
                        "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
                )));

        assertNoSensitivePayloadLogged(logText);
        assertTrue(logText.contains("QueryTimeoutException"));
    }

    @Test
    void handleClickHouseQueryShouldNotLogSensitiveCauseMessage() {
        RuntimeException cause = new RuntimeException(
                "SELECT * FROM kline_data WHERE token='must-not-log' AND payload='{secret}'"
        );
        String logText = captureGlobalExceptionHandlerLogs(() ->
                handler.handleClickHouseQuery(new ClickHouseQueryException("queryKline", cause)));

        assertNoSensitivePayloadLogged(logText);
        assertTrue(logText.contains("ClickHouseQueryException"));
        assertTrue(logText.contains("RuntimeException"));
    }

    @Test
    @DisplayName("所有 handler 均返回 ApiResponse 统一格式（含 timestamp）")
    void allHandlers_returnApiResponseWithTimestamp() {
        var r1 = handler.handleInvalidRequestParameter(new InvalidRequestParameterException("x"));
        var r2 = handler.handleNullPointer(new NullPointerException("x"));
        var r3 = handler.handleException(new Exception("x"));

        assertNotNull(Objects.requireNonNull(r1.getBody()).getTimestamp());
        assertNotNull(Objects.requireNonNull(r2.getBody()).getTimestamp());
        assertNotNull(Objects.requireNonNull(r3.getBody()).getTimestamp());
    }

    private static String captureGlobalExceptionHandlerLogs(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            action.run();
            StringBuilder logs = new StringBuilder();
            for (ILoggingEvent event : appender.list) {
                logs.append(event.getFormattedMessage()).append('\n');
                appendThrowableMessages(logs, event.getThrowableProxy());
            }
            return logs.toString();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private static void appendThrowableMessages(StringBuilder logs, IThrowableProxy throwableProxy) {
        if (throwableProxy == null) {
            return;
        }
        logs.append(throwableProxy.getClassName()).append(':')
                .append(throwableProxy.getMessage()).append('\n');
        appendThrowableMessages(logs, throwableProxy.getCause());
    }

    private static void assertNoSensitivePayloadLogged(String logText) {
        assertFalse(logText.contains("must-not-log"));
        assertFalse(logText.contains("payload"));
        assertFalse(logText.contains("SELECT *"));
    }
    @Test
    void authenticationBackendFailuresAreUnavailableAndDoNotLeakPrivateDetails() {
        for (RuntimeException failure : List.of(
                new InternalAuthenticationServiceException("synthetic-private-upstream"),
                new RevocationStoreUnavailableException("synthetic-private-upstream", null))) {
            var response = new AtomicReference<ResponseEntity<ApiResponse<Void>>>();
            String logs = captureGlobalExceptionHandlerLogs(() -> response.set(handler.handleAuthBackendUnavailable(failure)));
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.get().getStatusCode());
            assertEquals(BizCode.AUTH_BACKEND_UNAVAILABLE.getCode(), Objects.requireNonNull(response.get().getBody()).getCode());
            assertNotNull(response.get().getHeaders().getFirst(org.springframework.http.HttpHeaders.RETRY_AFTER));
            assertFalse(response.get().getBody().getMessage().contains("synthetic-private-upstream"));
            assertFalse(logs.contains("synthetic-private-upstream"));
        }
    }

}
