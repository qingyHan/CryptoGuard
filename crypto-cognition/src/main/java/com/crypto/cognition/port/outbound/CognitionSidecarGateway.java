package com.crypto.cognition.port.outbound;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Java 运行时访问 Python 认知 Sidecar 的唯一出站端口。
 *
 * <p>领域与应用服务只依赖此契约；基础地址、内部令牌、超时和 HTTP 客户端生命周期均由
 * {@code crypto-api-service} 的出站适配器拥有。</p>
 */
public interface CognitionSidecarGateway {

    boolean isEnabled();

    boolean isAlive();

    JsonNode get(String path);

    JsonNode post(String path, Object body);

    <T> T post(String path, Object body, Class<T> responseType);

    JsonNode delete(String path);

    /** Sidecar 调用、状态码或反序列化失败。 */
    class SidecarCallException extends RuntimeException {
        private final String path;
        private final int statusCode;

        public SidecarCallException(String path, int statusCode, String message, Throwable cause) {
            super("Python Sidecar " + path + " 调用失败（status=" + statusCode + "）：" + message, cause);
            this.path = path;
            this.statusCode = statusCode;
        }

        public String getPath() {
            return path;
        }

        public int getStatusCode() {
            return statusCode;
        }
    }
}
