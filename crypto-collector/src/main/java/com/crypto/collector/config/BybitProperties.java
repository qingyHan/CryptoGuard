package com.crypto.collector.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Bybit WebSocket配置属性
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "bybit.ws")
public class BybitProperties {

    /**
     * 是否启用Bybit采集
     */
    private boolean enabled = false;

    /**
     * WebSocket基础URL
     */
    private String baseUrl;

    /**
     * 订阅交易对列表
     */
    private List<String> symbols;

    /**
     * 重连间隔(毫秒)
     */
    private long reconnectInterval = 5000;
}
