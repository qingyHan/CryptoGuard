package com.crypto.common.exception;

/** 调用方输入违反已声明的规则，公开响应由请求边界统一生成。 */
public final class InvalidRequestParameterException extends IllegalArgumentException {

    public InvalidRequestParameterException(String message) {
        super(message);
    }
}
