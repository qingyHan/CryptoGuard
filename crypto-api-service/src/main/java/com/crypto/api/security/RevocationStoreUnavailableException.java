package com.crypto.api.security;

/**
 * 令牌吊销存储（Redis）不可用（FR-50 / N-09）。
 *
 * <p>认证仍然 fail-closed：令牌既不被当作有效，也不被当作「未登录」。调用方据此返回 503
 * {@code AUTH_BACKEND_UNAVAILABLE}，前端保留会话、显示服务故障并退避重试，而不是把用户送回登录页。</p>
 */
public class RevocationStoreUnavailableException extends RuntimeException {

    public RevocationStoreUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    /** 退避期内的拒绝：本次没有访问存储，没有原始异常（审查 R-02）。 */
    public RevocationStoreUnavailableException(String message) {
        super(message);
    }
}
