package com.crypto.common.exception;

/**
 * 加密货币系统自定义异常
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */

public class CryptoException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * 错误码
     */
    private String errorCode;

    public CryptoException(String message) {
        super(message);
    }

    public CryptoException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public CryptoException(String message, Throwable cause) {
        super(message, cause);
    }

    public CryptoException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public void setErrorCode(String errorCode) {
        this.errorCode = errorCode;
    }
}
