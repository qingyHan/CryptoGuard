package com.crypto.cognition.diagnostics;

import com.crypto.cognition.port.outbound.CognitionSidecarGateway;

/** 诊断边界的受控失败；异常原因保留给服务端，不对外返回连接或上游内容。 */
public final class CognitionDiagnosisException extends RuntimeException {
    public enum Failure {
        INPUT_REJECTED("诊断输入不满足要求"),
        UNAVAILABLE("认知诊断服务暂时不可用"),
        INVALID_RESPONSE("认知诊断服务返回了无效结果");

        private final String publicMessage;

        Failure(String publicMessage) {
            this.publicMessage = publicMessage;
        }
    }

    private final Failure failure;

    public CognitionDiagnosisException(Failure failure) {
        this(failure, null);
    }

    public CognitionDiagnosisException(Failure failure, Throwable cause) {
        super(failure.publicMessage, cause);
        this.failure = failure;
    }

    public Failure failure() {
        return failure;
    }

    public static CognitionDiagnosisException fromSidecarFailure(RuntimeException cause) {
        boolean rejected = cause instanceof CognitionSidecarGateway.SidecarCallException call
                && (call.getStatusCode() == 400 || call.getStatusCode() == 422);
        return new CognitionDiagnosisException(rejected ? Failure.INPUT_REJECTED : Failure.UNAVAILABLE, cause);
    }
}
