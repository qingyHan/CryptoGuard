package com.crypto.api.config;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.common.exception.DataValidationException;
import com.crypto.common.exception.InvalidRequestParameterException;
import com.crypto.cognition.cep.CepCompilationException;
import com.crypto.cognition.diagnostics.CognitionDiagnosisException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.accept.HeaderContentNegotiationStrategy;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.stream.Collectors;
import com.crypto.api.exception.ClickHouseQueryException;
import com.crypto.api.security.RevocationStoreUnavailableException;
import java.time.format.DateTimeParseException;
import java.util.concurrent.TimeoutException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 将异常映射为 HTTP 状态和 API 响应。
 * <p>
 * 覆盖范围：Bean Validation / 业务异常 / 认证鉴权 / HTTP 协议层 / 空指针 / 兜底。
 * 异常响应使用标准 {@link ApiResponse} 格式，406 仅在客户端接受 JSON 时带包络。
 * 内部细节不对外暴露。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final HeaderContentNegotiationStrategy ACCEPT_HEADER = new HeaderContentNegotiationStrategy();

    @ExceptionHandler(CognitionDiagnosisException.class)
    public ResponseEntity<ApiResponse<Void>> handleCognitionDiagnosis(
            CognitionDiagnosisException exception) {
        BizCode code = exception.failure() == CognitionDiagnosisException.Failure.INPUT_REJECTED
                ? BizCode.INVALID_PARAMETER : BizCode.SERVICE_UNAVAILABLE;
        log.warn("认知诊断失败: reason={}", exception.failure());
        return ResponseEntity.status(code.getHttpStatus())
                .body(ApiResponse.error(code.getCode(), exception.getMessage()));
    }

    @ExceptionHandler(CepCompilationException.class)
    public ResponseEntity<ApiResponse<Void>> handleCepCompilation(CepCompilationException exception) {
        BizCode code = exception.failure() == CepCompilationException.Failure.INPUT_REJECTED
                ? BizCode.INVALID_PARAMETER : BizCode.SERVICE_UNAVAILABLE;
        log.warn("CEP compilation failed: reason={}", exception.failure());
        return ResponseEntity.status(code.getHttpStatus())
                .body(ApiResponse.error(code.getCode(), exception.getMessage()));
    }

    /**
     * Bean Validation 校验失败（@Valid 触发）
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .collect(Collectors.joining("; "));
        log.warn("参数校验失败: {}", message);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.badRequest(message));
    }

    /**
     * 请求参数类型不匹配（e.g. 路径变量期望 Long 却传入字母）
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        Class<?> requiredType = e.getRequiredType();
        String msg = String.format("参数 '%s' 类型错误，期望 %s",
                e.getName(),
                requiredType != null ? requiredType.getSimpleName() : "?");
        log.warn("参数类型不匹配: {}", msg);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.badRequest(msg));
    }

    /**
     * 日期时间参数无法解析：此前未映射，落到 500。各入口能指明参数名的先自行转成 400，这里兜底。
     */
    @ExceptionHandler(DateTimeParseException.class)
    public ResponseEntity<ApiResponse<Void>> handleDateTimeParse(DateTimeParseException e) {
        String msg = "日期时间格式错误：'" + e.getParsedString() + "'，期望 UTC ISO-8601 或 yyyy-MM-dd HH:mm:ss";
        log.warn("日期时间参数无法解析");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.badRequest(msg));
    }

    /**
     * 缺少必需请求参数（@RequestParam required=true）
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParam(MissingServletRequestParameterException e) {
        String msg = "缺少必需参数: " + e.getParameterName();
        log.warn(msg);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.badRequest(msg));
    }

    /**
     * 请求体 JSON 解析失败（格式错误 / 非法 JSON）
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotReadable(HttpMessageNotReadableException e) {
        log.warn("请求体解析失败: type={}", exceptionType(e));
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.badRequest("请求体格式错误，请检查 JSON 是否合法"));
    }

    /**
     * 不支持的 HTTP 方法（405）
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        log.warn("不支持的 HTTP 方法: {}", e.getMethod());
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResponse.error(405, "该请求路径不支持 " + e.getMethod() + " 方法"));
    }

    /**
     * 未匹配到任何路由 / 静态资源（404，而非默认的 500）。
     * <p>Spring 6 在找不到 handler 时会把未注册路径丢给 ResourceHttpRequestHandler，
     * 当 classpath 内也无对应 static 资源时就抛 NoResourceFoundException，默认会被
     * 兜底 handler 当作 500。这里显式拦下并归位 404。</p>
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResource(
            NoResourceFoundException e) {
        log.warn("未匹配的路径: {}", e.getResourcePath());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.error(404, "请求路径不存在: /" + e.getResourcePath()));
    }

    /**
     * 不支持的 Content-Type（415）
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException e) {
        log.warn("不支持的 Content-Type: {}", e.getContentType());
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiResponse.error(415, "不支持的 Content-Type: " + e.getContentType()));
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<ApiResponse<Void>> handleMediaTypeNotAcceptable(
            HttpMediaTypeNotAcceptableException exception, NativeWebRequest request) {
        var response = ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE)
                .headers(exception.getHeaders())
                .varyBy(HttpHeaders.ACCEPT);
        if (!acceptsJson(request)) {
            return response.build();
        }
        return response.contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.error(HttpStatus.NOT_ACCEPTABLE.value(), "请求的响应媒体类型不可用"));
    }

    private static boolean acceptsJson(NativeWebRequest request) {
        try {
            MediaType bestMatch = null;
            for (MediaType mediaType : ACCEPT_HEADER.resolveMediaTypes(request)) {
                if (!mediaType.includes(MediaType.APPLICATION_JSON)) {
                    continue;
                }
                // 更具体的拒绝优先于范围更宽的通配项。
                if (bestMatch == null || mediaType.removeQualityValue().isMoreSpecific(bestMatch.removeQualityValue())) {
                    bestMatch = mediaType;
                }
            }
            return bestMatch != null && bestMatch.getQualityValue() > 0;
        } catch (HttpMediaTypeNotAcceptableException invalidAccept) {
            return false;
        }
    }

    /**
     * Spring Security 鉴权失败（403 Forbidden）
     * <p>注：Spring Security 默认由 AccessDeniedHandler 处理，此处作二重保障。</p>
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(AccessDeniedException e) {
        log.warn("拒绝访问: type={}", exceptionType(e));
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResponse.error(403, "权限不足，拒绝访问"));
    }

    /**
     * Spring Security 认证失败（401 Unauthorized）
     */
    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiResponse<Void>> handleAuthentication(AuthenticationException e) {
        log.warn("认证失败: type={}", exceptionType(e));
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiResponse.error(401, "认证失败，请重新登录"));
    }

    /** 认证基础设施不可用，与凭据拒绝区分；会话状态与重试由调用方决定。 */
    @ExceptionHandler({RevocationStoreUnavailableException.class, AuthenticationServiceException.class})
    public ResponseEntity<ApiResponse<Void>> handleAuthBackendUnavailable(
            RuntimeException e) {
        log.warn("认证后端不可用 type={}", exceptionType(e));
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "5")
                .body(ApiResponse.error(BizCode.AUTH_BACKEND_UNAVAILABLE.getCode(),
                        "Authentication backend unavailable"));
    }

    /**
     * 业务异常（BizCode 携带 HTTP 状态码）
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusiness(BusinessException e) {
        int statusCode = e.getHttpStatus() != null ? e.getHttpStatus().value() : 500;
        log.warn("业务异常 code={} status={} type={}", e.getBizCode(), statusCode, exceptionType(e));
        return ResponseEntity.status(statusCode)
                .body(ApiResponse.error(e.getBizCode(), e.getMessage()));
    }

    /**
     * 数据校验异常
     */
    @ExceptionHandler(DataValidationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataValidation(DataValidationException e) {
        log.warn("数据校验异常: type={}", exceptionType(e));
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(BizCode.INVALID_PARAMETER.getCode(), e.getMessage()));
    }

    /**
     * 调用入口已确认的无效参数返回统一公开提示。
     */
    @ExceptionHandler(InvalidRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidRequestParameter(InvalidRequestParameterException e) {
        log.warn("参数错误: type={}", exceptionType(e));
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.badRequest("请求参数不合法"));
    }

    /**
     * 空指针 — 通常表示代码逻辑缺陷
     */
    @ExceptionHandler(NullPointerException.class)
    public ResponseEntity<ApiResponse<Void>> handleNullPointer(NullPointerException e) {
        log.error("空指针异常: type={}", exceptionType(e));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error(500, "数据异常，请稍后重试"));
    }

    /**
     * ClickHouse 查询异常按底层原因映射 HTTP 状态：
     * - 超时 → 504 Gateway Timeout
     * - 通信失败 → 503 Service Unavailable
     * - 其他 → 500
     */
    @ExceptionHandler(ClickHouseQueryException.class)
    public ResponseEntity<ApiResponse<Void>> handleClickHouseQuery(
            ClickHouseQueryException e) {
        Throwable cause = e.getCause();
        ClickHouseQueryException.FailureKind kind = e.failureKind();
        log.error("ClickHouse 查询失败 sqlKey={} type={} cause={}",
                e.getSqlKey(), exceptionType(e), exceptionType(cause));
        if (kind == ClickHouseQueryException.FailureKind.TIMEOUT) {
            return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                    .body(ApiResponse.error(504, "查询超时，请缩小时间范围后重试"));
        }
        if (kind == ClickHouseQueryException.FailureKind.UNAVAILABLE) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiResponse.error(503, "数据服务暂不可用，请稍后重试"));
        }
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error(500, "查询执行失败"));
    }

    /**
     * 数据访问层资源失败（数据库 / 第三方依赖宕机）→ 503 Service Unavailable
     */
    @ExceptionHandler(DataAccessResourceFailureException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataAccessUnavailable(
            DataAccessResourceFailureException e) {
        log.error("依赖服务暂不可用: type={}", exceptionType(e));
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponse.error(503, "依赖服务暂不可用，请稍后重试"));
    }

    /**
     * 超时类异常（JDBC / HTTP client） → 504 Gateway Timeout
     */
    @ExceptionHandler({
            TimeoutException.class,
            QueryTimeoutException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleTimeout(Exception e) {
        log.error("请求超时: type={}", exceptionType(e));
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                .body(ApiResponse.error(504, "请求超时，请稍后重试或缩小查询范围"));
    }

    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleAsyncResponseUnavailable() {
        log.debug("异步响应已不可用，结束响应处理");
    }

    /**
     * 兜底处理所有未捕获的异常 — 隐藏内部细节，仅写日志
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleException(Exception e) {
        log.error("未处理的异常: type={}", exceptionType(e));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error(500, "服务器内部错误，请稍后重试"));
    }

    private static String exceptionType(Throwable e) {
        return e == null ? "UnknownCause" : e.getClass().getSimpleName();
    }
}
