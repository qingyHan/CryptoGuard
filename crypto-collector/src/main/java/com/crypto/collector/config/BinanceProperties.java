package com.crypto.collector.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Binance WebSocket配置属性
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "binance.ws")
public class BinanceProperties {

    /**
     * 是否启用Binance采集
     */
    private boolean enabled = false;

    /**
     * WebSocket基础URL
     */
    private String baseUrl;

    /**
     * 备用WebSocket基础URL列表（用于区域限制时自动回退）
     */
    private List<String> fallbackBaseUrls = List.of("wss://stream.binance.us:9443");

    /**
     * 端点全局惩罚窗口（毫秒）
     * 当端点出现明显地域限制/状态码异常时，短期内不再重试该端点。
     */
    private long endpointPenaltyMs = 300000;

    /**
     * 符号级端点惩罚窗口（毫秒）
     * 当某符号在某端点不可用时，对该符号-端点组合进行短期降权。
     */
    private long symbolEndpointPenaltyMs = 900000;

    /**
     * 符号重连退避基线（毫秒）
     * 所有端点失败后按指数退避，避免长尾币对反复重连刷屏。
     */
    private long symbolRetryBackoffBaseMs = 30000;

    /**
     * 符号重连退避上限（毫秒）
     */
    private long symbolRetryBackoffMaxMs = 600000;

    /**
     * 符号连续 stale 判定阈值
     * 达到阈值后，将该符号的 Binance 数据源临时降级为非必选。
     */
    private int symbolAvailabilityStaleThreshold = 3;

    /**
     * 符号可用性抑制窗口（毫秒）
     * 抑制期间该符号不会将 Binance 计入 expected source。
     */
    private long symbolAvailabilitySuppressMs = 1800000;

    /**
     * 需要订阅的交易对列表
     */
    private List<String> symbols;

    /**
     * 单条 Binance WebSocket 连接承载的最大 symbol 数量。
     * 使用 combined stream 聚合多个交易对，降低单机连接、线程和心跳开销。
     */
    private int connectionBatchSize = 10;

    /**
     * 重连间隔(毫秒)
     */
    private long reconnectInterval = 5000;

    /**
     * 心跳间隔(毫秒)
     */
    private long pingInterval = 30000;
}
