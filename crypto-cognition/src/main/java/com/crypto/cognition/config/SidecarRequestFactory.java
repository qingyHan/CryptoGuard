package com.crypto.cognition.config;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;

/**
 * 构造 Java → Python sidecar 请求的唯一入口。
 * <p>
 * Python sidecar 的 {@code app/security.py} 对 {@code /api/cognition/**} 与 {@code /ready}
 * 强制校验 {@code X-Internal-Token}；缺失该头会被 401 拒绝。而 Java 侧每个 sidecar 调用点
 * 都自带"优雅降级"分支（模板叙事 / 本地正则 / 模板报告），所以鉴权失败**不会抛异常、不会告警**，
 * 只会让用户看到降级结果——这类故障极难定位。
 * </p>
 * <p>
 * 把请求构造收敛到这里，令牌注入就只有一处实现；
 * {@code SidecarInternalTokenContractTest} 用源码扫描保证新调用点不会绕过本工厂。
 * </p>
 *
 * @since 3.1.0
 */
public final class SidecarRequestFactory {

    private SidecarRequestFactory() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    /**
     * 构造一个带内部鉴权头的 JSON POST 请求。
     *
     * @param targetUrl     sidecar 完整端点 URL
     * @param jsonPayload   已序列化的 JSON 请求体
     * @param timeout       请求超时
     * @param internalToken 内部令牌；为 null 或空白时不发送该头（本地无鉴权部署）
     * @return 可直接交给 {@code HttpClient#send} 的请求
     */
    public static HttpRequest jsonPost(
            String targetUrl,
            String jsonPayload,
            Duration timeout,
            String internalToken) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(targetUrl))
                .header("Content-Type", "application/json")
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload));

        if (internalToken != null && !internalToken.isBlank()) {
            builder.header("X-Internal-Token", internalToken);
        }

        return builder.build();
    }
}
