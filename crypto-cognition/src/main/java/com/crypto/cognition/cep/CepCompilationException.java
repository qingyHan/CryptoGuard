package com.crypto.cognition.cep;

/** 编译边界的受控失败，不将上游响应或连接信息透传给用户。 */
public final class CepCompilationException extends RuntimeException {
    public enum Failure {
        INPUT_REJECTED("规则无法完整编译，请检查交易对、窗口、连接词与条件"),
        UNAVAILABLE("规则编译服务暂时不可用"),
        INVALID_RESPONSE("规则编译服务返回了无效规则");

        private final String publicMessage;

        Failure(String publicMessage) {
            this.publicMessage = publicMessage;
        }
    }

    private final Failure failure;

    public CepCompilationException(Failure failure) {
        this(failure, null);
    }

    public CepCompilationException(Failure failure, Throwable cause) {
        super(failure.publicMessage, cause);
        this.failure = failure;
    }

    public Failure failure() {
        return failure;
    }
}
