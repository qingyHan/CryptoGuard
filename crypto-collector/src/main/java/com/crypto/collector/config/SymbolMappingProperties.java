package com.crypto.collector.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 交易所符号映射配置
 */
@Data
@Component
@ConfigurationProperties(prefix = "symbol-mapping")
public class SymbolMappingProperties {

    /**
     * 是否启用映射中心
     */
    private boolean enabled = true;

    /**
     * 映射接口地址
     */
    private String apiUrl = "http://localhost:8080/api/internal/symbol-mappings";

    /** 服务到服务内部令牌；不会使用最终用户或管理员凭证。 */
    private String authToken = "";

    /**
     * 刷新间隔（毫秒）
     */
    private long refreshIntervalMs = 60000;

    /**
     * 连接超时（毫秒）
     */
    private int connectTimeoutMs = 3000;

    /**
     * 读取超时（毫秒）
     */
    private int readTimeoutMs = 5000;
}
