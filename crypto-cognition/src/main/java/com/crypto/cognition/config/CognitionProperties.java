package com.crypto.cognition.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 认知层 Spring 配置属性映射类。
 * <p>
 * 从 application-cognition.yml 中绑定 "cognition" 前缀的配置参数。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Data
@ConfigurationProperties(prefix = "cognition")
public class CognitionProperties {

    /** 是否启用认知模块，默认启用 */
    private boolean enabled = true;

    /**
     * Python 认知引擎基本 URL。
     * <p>
     * 与 {@code cognition.py.base-url}（CognitionPyClient 使用）含义一致；
     * 容器化默认指向 docker-compose service 名 {@code http://crypto-cognition-py:8090}。
     * 本地 dev 单服务起 uvicorn 时可覆盖为 {@code http://localhost:8090}。
     * </p>
     */
    private String pythonEngineUrl = "http://crypto-cognition-py:8090";

    /** Python sidecar 互通配置（与 CognitionPyClient 共用同一批 {@code cognition.py.*} 属性） */
    private PyProperties py = new PyProperties();

    /** 大语言模型（LLM）相关配置 */
    private LlmProperties llm = new LlmProperties();

    /** 案例库（Case Library）向量召回相关配置 */
    private CaseLibProperties caselib = new CaseLibProperties();

    @Data
    public static class PyProperties {
        /**
         * 调用 Python sidecar 时携带的内部鉴权令牌（请求头 {@code X-Internal-Token}）。
         * <p>
         * 绑定 {@code cognition.py.internal-token}，与 {@code CognitionPyClient} 读取的是同一个属性，
         * 容器环境由 {@code COGNITION_PY_INTERNAL_TOKEN} 注入。Python 侧 {@code app/security.py}
         * 对 {@code /api/cognition/**} 与 {@code /ready} 强制校验该头，未配置令牌时 sidecar fail-closed。
         * 留空表示本地无鉴权部署，此时不发送该请求头。
         * </p>
         */
        private String internalToken = "";
    }

    @Data
    public static class CaseLibProperties {
        /** 是否启用案例库功能，默认启用 */
        private boolean enabled = true;

        /** PostgreSQL 数据源配置 */
        private PgDataSourceProperties datasource = new PgDataSourceProperties();
    }

    @Data
    public static class PgDataSourceProperties {
        /** JDBC 链接 URL */
        private String url = "jdbc:postgresql://localhost:5432/crypto_analysis";

        /** 数据库用户名 */
        private String username = "postgres";

        /** 数据库密码 */
        private String password = "";

        /** 驱动类名 */
        private String driverClassName = "org.postgresql.Driver";
    }

    @Data
    public static class LlmProperties {
        /** 主分析模型客户端配置 */
        private HttpClientProperties primary = new HttpClientProperties();

        /** 次级备用模型客户端配置 */
        private HttpClientProperties secondary = new HttpClientProperties();

        /** 预算控制参数 */
        private BudgetProperties budget = new BudgetProperties();

        /** 缓存控制参数 */
        private CacheProperties cache = new CacheProperties();
    }

    @Data
    public static class HttpClientProperties {
        /** 提供商名称（如 openai-compatible 等） */
        private String provider;

        /** 模型唯一标识符 */
        private String model;

        /** API 端点请求 URL */
        private String apiUrl;

        /** API 访问密钥 */
        private String apiKey;

        /** 请求超时时长（单位：秒） */
        private int timeoutSeconds = 30;

        /** 最大失败重试次数 */
        private int maxRetries = 2;
    }

    @Data
    public static class BudgetProperties {
        /** 日度 Token 消费上限 */
        private int dailyTokens = 5000000;

        /** 月度 Token 消费上限 */
        private int monthlyTokens = 150000000;

        /** 警报水位线百分比（如 80 表示达到 80% 触发警告） */
        private int alertThresholdPct = 80;

        /** Slack Webhook 链接地址 */
        private String slackWebhookUrl = "";
    }

    @Data
    public static class CacheProperties {
        /** 是否启用 Redis 缓存 */
        private boolean enabled = true;

        /** 缓存的生存时间（TTL，单位：小时） */
        private int ttlHours = 6;
    }
}
