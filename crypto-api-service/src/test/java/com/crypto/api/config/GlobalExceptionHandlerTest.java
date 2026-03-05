package com.crypto.api.config;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.List;
import java.util.Objects;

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
    @SuppressWarnings("null")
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
    @DisplayName("AuthenticationException → 401")
    void handleAuthentication_returns401() {
        InsufficientAuthenticationException ex = new InsufficientAuthenticationException("token expired");

        ResponseEntity<ApiResponse<Void>> response = handler.handleAuthentication(ex);

        assertEquals(401, response.getStatusCode().value());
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

    // ─── 原有兼容测试 ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("IllegalArgumentException → 400")
    void handleIllegalArgument_returnsBadRequest() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleIllegalArgument(new IllegalArgumentException("参数不合法"));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("参数不合法", Objects.requireNonNull(response.getBody()).getMessage());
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
    @DisplayName("所有 handler 均返回 ApiResponse 统一格式（含 timestamp）")
    void allHandlers_returnApiResponseWithTimestamp() {
        var r1 = handler.handleIllegalArgument(new IllegalArgumentException("x"));
        var r2 = handler.handleNullPointer(new NullPointerException("x"));
        var r3 = handler.handleException(new Exception("x"));

        assertNotNull(Objects.requireNonNull(r1.getBody()).getTimestamp());
        assertNotNull(Objects.requireNonNull(r2.getBody()).getTimestamp());
        assertNotNull(Objects.requireNonNull(r3.getBody()).getTimestamp());
    }
}

