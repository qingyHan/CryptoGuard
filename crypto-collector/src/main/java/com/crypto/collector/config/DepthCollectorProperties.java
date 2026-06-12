package com.crypto.collector.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * 盘口深度采集配置（{@code crypto.collector.depth.*}）。
 *
 * @author Qingyang Han
 * @since 2.2.0
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "crypto.collector.depth")
public class DepthCollectorProperties {

    /** 是否启用盘口深度采集（默认关闭，避免在未配置时引入额外外连）。 */
    private boolean enabled = false;

    /** Binance 组合流基础 URL。 */
    private String binanceWsBaseUrl = "wss://stream.binance.com:9443";

    /** 部分深度档数（Binance 支持 5/10/20）。 */
    private int levels = 20;

    /** 推流刷新频率（Binance 支持 100ms / 1000ms；100 更实时）。 */
    private int updateSpeedMs = 100;

    /**
     * 显式指定采集的归一化交易对（BASE-QUOTE）。为空时回落到
     * SymbolMappingClient 提供的 binance 源 symbol 全集。
     */
    private List<String> symbols = List.of();

    /** 单条组合流最多订阅的 symbol 数（过多会超出交易所单连接上限，分组建连）。 */
    private int maxStreamsPerConnection = 50;

    /** 连接健康巡检间隔（毫秒）：断线后由巡检触发重连。 */
    private long monitorIntervalMs = 15000;

    /** 是否把每条快照同时发布到 Kafka crypto-depth（false 则仅写 Redis 快照）。 */
    private boolean publishKafka = true;

    /** Redis 最新快照 TTL（秒）：超时未刷新即视为陈旧，API 读不到回落。 */
    private long snapshotTtlSeconds = 30;
}
