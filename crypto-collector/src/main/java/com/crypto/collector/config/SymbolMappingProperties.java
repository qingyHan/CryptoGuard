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
    private String apiUrl = "http://localhost:8080/api/v2/market/mappings";

    /**
     * 认证接口地址；配置用户名和密码后启用服务到服务登录
     */
    private String authUrl = "http://localhost:8080/api/v2/auth/login";

    /**
     * 读取映射接口使用的服务账号
     */
    private String authUsername = "";

    /**
     * 读取映射接口使用的服务账号密码
     */
    private String authPassword = "";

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
