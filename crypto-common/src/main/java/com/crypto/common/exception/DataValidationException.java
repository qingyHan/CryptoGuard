package com.crypto.common.exception;

/**
 * 数据验证异常
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
public class DataValidationException extends CryptoException {

    private static final long serialVersionUID = 1L;

    public DataValidationException(String message) {
        super("DATA_VALIDATION_ERROR", message); // 使用父类的构造方法
    }

    public DataValidationException(String message, Throwable cause) {
        super("DATA_VALIDATION_ERROR", message, cause); // 使用父类的构造方法
    }
}
