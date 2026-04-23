package com.crypto.api.exception;

import org.springframework.http.HttpStatus;

/**
 * 业务层基础异常。
 *
 * <p>统一的 HTTP 状态码 + 业务错误码 + 可读消息，由 {@link com.crypto.api.config.GlobalExceptionHandler} 拦截处理。</p>
 *
 * <pre>
 * throw new BusinessException(BizCode.SYMBOL_NOT_FOUND, "BTC-USDT not found");
 * </pre>
 */
public class BusinessException extends RuntimeException {

    private final int bizCode;
    private final HttpStatus httpStatus;

    public BusinessException(BizCode code, String message) {
        super(message);
        this.bizCode    = code.getCode();
        this.httpStatus = code.getHttpStatus();
    }

    public BusinessException(BizCode code, String message, Throwable cause) {
        super(message, cause);
        this.bizCode    = code.getCode();
        this.httpStatus = code.getHttpStatus();
    }

    public int getBizCode()       { return bizCode;     }
    public HttpStatus getHttpStatus() { return httpStatus; }

    // ─── 常用工厂方法 ─────────────────────────────────────────────────────────

    public static BusinessException notFound(String resource) {
        return new BusinessException(BizCode.RESOURCE_NOT_FOUND, resource + " 不存在");
    }

    public static BusinessException forbidden(String action) {
        return new BusinessException(BizCode.ACCESS_DENIED, "无权执行操作：" + action);
    }

    public static BusinessException unauthenticated(String reason) {
        return new BusinessException(BizCode.UNAUTHENTICATED, reason);
    }

    public static BusinessException conflict(String reason) {
        return new BusinessException(BizCode.RESOURCE_CONFLICT, reason);
    }

    public static BusinessException badRequest(String reason) {
        return new BusinessException(BizCode.INVALID_PARAMETER, reason);
    }
}
