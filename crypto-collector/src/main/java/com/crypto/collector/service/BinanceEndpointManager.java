package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.net.URI;

/**
 * Binance WebSocket 端点管理器
 * <p>
 * 负责管理 Binance 多端点连接策略，包含端点优选、惩罚退避、
 * 区域限制检测和符号级可用性抑制等功能。
 * 从 DataCollectorService 中提取，遵循单一职责原则。
 * </p>
 */
@Slf4j
@Component
@SuppressWarnings("null")
public class BinanceEndpointManager {

    private static final String DEFAULT_BINANCE_WS_BASE_URL = "wss://stream.binance.com:9443";

    private final BinanceProperties binanceProperties;
    private final SymbolMappingClient symbolMappingClient;

    private final Map<String, String> preferredEndpointBySymbol = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Long>> endpointPenaltyUntilBySymbol = new ConcurrentHashMap<>();
    private final Map<String, Long> endpointPenaltyUntilGlobal = new ConcurrentHashMap<>();
    private final Map<String, Integer> reconnectFailuresBySymbol = new ConcurrentHashMap<>();
    private final Map<String, Long> nextRetryAtBySymbol = new ConcurrentHashMap<>();
    private final Map<String, Integer> staleCyclesBySymbol = new ConcurrentHashMap<>();
    private final Map<String, Long> sourceSuppressedUntilByStdSymbol = new ConcurrentHashMap<>();

    public BinanceEndpointManager(BinanceProperties binanceProperties,
                                  SymbolMappingClient symbolMappingClient) {
        this.binanceProperties = binanceProperties;
        this.symbolMappingClient = symbolMappingClient;
    }

    // ==================== 端点选择 ====================

    /**
     * 构建指定交易对的候选端点列表（优先端点排前）
     */
    public List<String> buildEndpointCandidatesForSymbol(String symbol) {
        LinkedHashSet<String> endpoints = new LinkedHashSet<>();
        String preferred = preferredEndpointBySymbol.get(symbol);
        if (isAllowedSourceEndpoint(preferred)) {
            endpoints.add(preferred);
        }
        endpoints.addAll(buildEndpointCandidates());
        return new ArrayList<>(endpoints);
    }

    /**
     * 判断指定端点是否允许该交易对连接（排除受惩罚的端点）
     */
    public boolean isEndpointAllowedForSymbol(String symbol, String endpoint) {
        long now = System.currentTimeMillis();

        Long globalUntil = endpointPenaltyUntilGlobal.get(endpoint);
        if (globalUntil != null) {
            if (globalUntil > now) {
                return false;
            }
            endpointPenaltyUntilGlobal.remove(endpoint, globalUntil);
        }

        Map<String, Long> symbolPenaltyMap = endpointPenaltyUntilBySymbol.get(symbol);
        if (symbolPenaltyMap == null) {
            return true;
        }
        Long symbolUntil = symbolPenaltyMap.get(endpoint);
        if (symbolUntil == null) {
            return true;
        }
        if (symbolUntil > now) {
            return false;
        }
        symbolPenaltyMap.remove(endpoint, symbolUntil);
        return true;
    }

    /**
     * 构建 Binance WebSocket URL
     */
    public String buildWsUrl(String baseUrl, String symbol) {
        return buildWsUrl(baseUrl, List.of(symbol));
    }

    /**
     * 构建 Binance combined stream WebSocket URL。
     * 单 symbol 时保持兼容旧地址，多 symbol 时使用 /stream?streams=... 聚合订阅。
     */
    public String buildWsUrl(String baseUrl, List<String> symbols) {
        String normalizedBaseUrl = (baseUrl == null || baseUrl.isBlank())
                ? DEFAULT_BINANCE_WS_BASE_URL
                : baseUrl.trim();
        String prefix = normalizedBaseUrl.endsWith("/")
                ? normalizedBaseUrl.substring(0, normalizedBaseUrl.length() - 1)
                : normalizedBaseUrl;

        LinkedHashSet<String> streams = new LinkedHashSet<>();
        if (symbols != null) {
            for (String symbol : symbols) {
                String normalized = normalizeBinanceSubscriptionSymbol(symbol);
                if (!normalized.isBlank()) {
                    streams.add(normalized.toLowerCase() + "@trade");
                }
            }
        }
        if (streams.isEmpty()) {
            return prefix + "/ws";
        }
        if (streams.size() == 1) {
            return prefix + "/ws/" + streams.iterator().next();
        }
        return prefix + "/stream?streams=" + String.join("/", streams);
    }

    // ==================== 连接结果标记 ====================

    /**
     * 标记端点连接成功：设为优先端点并清除失败计数
     */
    public void markEndpointSuccess(String symbol, String endpoint) {
        if (symbol == null || symbol.isBlank() || endpoint == null || endpoint.isBlank()) {
            return;
        }
        preferredEndpointBySymbol.put(symbol, endpoint);
        reconnectFailuresBySymbol.remove(symbol);
        nextRetryAtBySymbol.remove(symbol);
        Map<String, Long> symbolPenaltyMap = endpointPenaltyUntilBySymbol.get(symbol);
        if (symbolPenaltyMap != null) {
            symbolPenaltyMap.remove(endpoint);
        }
    }

    /**
     * 标记端点连接失败：根据错误类型施加惩罚
     */
    public void markEndpointFailure(String symbol, String endpoint, Exception exception) {
        String err = exception == null ? "" : String.valueOf(exception.getMessage());
        if (endpoint == null || endpoint.isBlank()) {
            return;
        }
        long now = System.currentTimeMillis();

        if (isBinanceRegionalRestrictionError(err)) {
            long penaltyMs = Math.max(30000L, binanceProperties.getEndpointPenaltyMs());
            endpointPenaltyUntilGlobal.put(endpoint, now + penaltyMs);
            log.warn("Binance endpoint {} marked unavailable for {}ms due to region restriction: {}",
                    endpoint, penaltyMs, abbreviateError(err));
        }

        if (symbol != null && !symbol.isBlank() && isBinanceSymbolConstraintError(err)) {
            long penaltyMs = Math.max(30000L, binanceProperties.getSymbolEndpointPenaltyMs());
            endpointPenaltyUntilBySymbol
                    .computeIfAbsent(symbol, key -> new ConcurrentHashMap<>())
                    .put(endpoint, now + penaltyMs);
            log.info("Binance endpoint {} penalized for symbol {} during {}ms: {}",
                    endpoint, symbol, penaltyMs, abbreviateError(err));
        }
    }

    // ==================== 符号新鲜度/陈旧度 ====================

    /**
     * 标记交易对收到新数据（解除抑制、重置陈旧计数）
     */
    public void markSymbolFresh(String sourceSymbol, String stdSymbol) {
        String normalizedSource = normalizeBinanceSubscriptionSymbol(sourceSymbol);
        if (!normalizedSource.isBlank()) {
            resetStaleCycle(normalizedSource);
        }
        String normalizedStd = normalizeToStdSymbol(stdSymbol);
        if (normalizedStd != null && !normalizedStd.isBlank()) {
            sourceSuppressedUntilByStdSymbol.remove(normalizedStd);
        }
    }

    /**
     * 重置指定交易对的陈旧周期计数
     */
    public void resetStaleCycle(String sourceSymbol) {
        if (sourceSymbol == null || sourceSymbol.isBlank()) {
            return;
        }
        staleCyclesBySymbol.remove(sourceSymbol);
    }

    /**
     * 标记交易对为陈旧状态（达到阈值后触发抑制）
     */
    public void markSymbolStale(String sourceSymbol, String stdSymbol) {
        if (sourceSymbol == null || sourceSymbol.isBlank()) {
            return;
        }
        int staleCycles = staleCyclesBySymbol.merge(sourceSymbol, 1, Integer::sum);
        int threshold = Math.max(1, binanceProperties.getSymbolAvailabilityStaleThreshold());
        if (staleCycles < threshold) {
            return;
        }
        String resolvedStdSymbol = normalizeToStdSymbol(stdSymbol);
        if (resolvedStdSymbol == null || resolvedStdSymbol.isBlank()) {
            resolvedStdSymbol = resolveStdSymbol(sourceSymbol);
        }
        if (resolvedStdSymbol == null || resolvedStdSymbol.isBlank()) {
            return;
        }
        long suppressMs = Math.max(60000L, binanceProperties.getSymbolAvailabilitySuppressMs());
        long suppressUntil = System.currentTimeMillis() + suppressMs;
        sourceSuppressedUntilByStdSymbol.put(resolvedStdSymbol, suppressUntil);
        log.warn("Binance symbol availability suppressed: sourceSymbol={}, stdSymbol={}, staleCycles={}, suppressMs={}",
                sourceSymbol, resolvedStdSymbol, staleCycles, suppressMs);
    }

    // ==================== 符号映射 ====================

    /**
     * 解析 Binance 原始交易对到标准化交易对
     */
    public String resolveStdSymbol(String sourceSymbol) {
        String normalizedSource = normalizeBinanceSubscriptionSymbol(sourceSymbol);
        if (normalizedSource.isBlank()) {
            return null;
        }
        String mapped = symbolMappingClient.mapStdSymbol("binance", normalizedSource);
        if (mapped != null && !mapped.isBlank()) {
            return normalizeToStdSymbol(mapped);
        }
        return normalizeToStdSymbol(normalizedSource);
    }

    /**
     * 检查指定标准化交易对的 Binance 数据源是否被抑制
     */
    public boolean isSourceSuppressedForSymbol(String stdSymbol) {
        String normalized = normalizeToStdSymbol(stdSymbol);
        if (normalized == null || normalized.isBlank()) {
            return false;
        }
        Long until = sourceSuppressedUntilByStdSymbol.get(normalized);
        if (until == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (until > now) {
            return true;
        }
        sourceSuppressedUntilByStdSymbol.remove(normalized, until);
        return false;
    }

    /**
     * 标准化 Binance 订阅交易对（去连字符、大写）
     */
    public String normalizeBinanceSubscriptionSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return "";
        }
        return symbol.replace("-", "").trim().toUpperCase();
    }

    // ==================== 重连退避 ====================

    /**
     * 判断指定交易对是否处于重连退避期
     */
    public boolean isReconnectBackoffActive(String symbol) {
        Long nextRetry = nextRetryAtBySymbol.get(symbol);
        return nextRetry != null && nextRetry > System.currentTimeMillis();
    }

    /**
     * 获取指定交易对剩余的重连退避时间（毫秒）
     */
    public long remainingReconnectBackoffMs(String symbol) {
        Long nextRetry = nextRetryAtBySymbol.get(symbol);
        if (nextRetry == null) {
            return 0L;
        }
        return Math.max(0L, nextRetry - System.currentTimeMillis());
    }

    /**
     * 调度重连退避（指数退避 + 达到阈值后触发抑制）
     */
    public void scheduleReconnectBackoff(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return;
        }
        int failures = reconnectFailuresBySymbol.merge(symbol, 1, Integer::sum);
        long backoffMs = computeBackoffMs(failures);
        long nextRetryAt = System.currentTimeMillis() + backoffMs;
        nextRetryAtBySymbol.put(symbol, nextRetryAt);
        // 降噪：首次失败 WARN 一次（提示开始重连），后续退避重试降 DEBUG，
        // 避免无外网/交易所不可达时每 30s × N symbol 刷屏。达到抑制阈值时下方另有 WARN。
        if (failures == 1) {
            log.warn("Binance reconnect backoff started: symbol={}, backoffMs={}", symbol, backoffMs);
        } else {
            log.debug("Binance reconnect backoff: symbol={}, failures={}, backoffMs={}",
                    symbol, failures, backoffMs);
        }

        int threshold = Math.max(1, binanceProperties.getSymbolAvailabilityStaleThreshold());
        if (failures >= threshold) {
            String resolvedStdSymbol = resolveStdSymbol(symbol);
            if (resolvedStdSymbol != null && !resolvedStdSymbol.isBlank()) {
                long suppressMs = Math.max(60000L, binanceProperties.getSymbolAvailabilitySuppressMs());
                sourceSuppressedUntilByStdSymbol.put(resolvedStdSymbol, System.currentTimeMillis() + suppressMs);
                log.warn("Binance symbol suppressed after repeated connect failures: symbol={}, stdSymbol={}, failures={}, suppressMs={}",
                        symbol, resolvedStdSymbol, failures, suppressMs);
            }
        }
    }

    // ==================== 生命周期 ====================

    // ==================== 共享工具方法 ====================

    /**
     * 将原始交易对符号标准化为 BASE-QUOTE 格式
     * <p>
     * 例如："BTCUSDT" → "BTC-USDT"，"BTC_USDT" → "BTC-USDT"，"BTC-USDT" → "BTC-USDT"
     * </p>
     */
    public static String normalizeToStdSymbol(String rawSymbol) {
        if (rawSymbol == null || rawSymbol.isBlank()) {
            return null;
        }
        String value = rawSymbol.trim().toUpperCase().replace("_", "-");
        if (value.contains("-")) {
            return value;
        }
        if (value.endsWith("USDT") && value.length() > 4) {
            return value.substring(0, value.length() - 4) + "-USDT";
        }
        if (value.endsWith("USDC") && value.length() > 4) {
            return value.substring(0, value.length() - 4) + "-USDC";
        }
        if (value.endsWith("BTC") && value.length() > 3) {
            return value.substring(0, value.length() - 3) + "-BTC";
        }
        if (value.endsWith("ETH") && value.length() > 3) {
            return value.substring(0, value.length() - 3) + "-ETH";
        }
        return value;
    }

    // ==================== 内部辅助方法 ====================

    private List<String> buildEndpointCandidates() {
        Set<String> endpoints = new LinkedHashSet<>();
        String primary = binanceProperties.getBaseUrl();
        if (!isAllowedSourceEndpoint(primary)) {
            primary = DEFAULT_BINANCE_WS_BASE_URL;
        }
        endpoints.add(primary.trim());

        List<String> fallbacks = binanceProperties.getFallbackBaseUrls();
        if (fallbacks != null) {
            for (String fallback : fallbacks) {
                if (isAllowedSourceEndpoint(fallback)) {
                    endpoints.add(fallback.trim());
                }
            }
        }
        endpoints.add("wss://data-stream.binance.vision");
        return new ArrayList<>(endpoints);
    }

    private boolean isAllowedSourceEndpoint(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return false;
        }
        try {
            String host = URI.create(endpoint.trim()).getHost();
            if (host != null && (host.equalsIgnoreCase("binance.us")
                    || host.endsWith(".binance.us"))) {
                log.warn("Ignoring Binance US endpoint in Binance source configuration: {}", endpoint);
                return false;
            }
            return true;
        } catch (IllegalArgumentException ex) {
            log.warn("Ignoring malformed Binance endpoint: {}", endpoint);
            return false;
        }
    }

    private long computeBackoffMs(int failures) {
        long baseMs = Math.max(1000L, binanceProperties.getSymbolRetryBackoffBaseMs());
        long maxMs = Math.max(baseMs, binanceProperties.getSymbolRetryBackoffMaxMs());
        if (failures <= 1) {
            return baseMs;
        }
        long value = baseMs;
        int retries = Math.min(failures - 1, 8);
        for (int i = 0; i < retries; i++) {
            if (value >= (maxMs / 2)) {
                return maxMs;
            }
            value = value * 2;
        }
        return Math.min(value, maxMs);
    }

    private boolean isBinanceRegionalRestrictionError(String message) {
        String normalized = message == null ? "" : message.toLowerCase();
        return normalized.contains("status code 451")
                || normalized.contains("status code 403")
                || normalized.contains("forbidden")
                || normalized.contains("restricted location")
                || normalized.contains("service unavailable from a restricted location");
    }

    private boolean isBinanceSymbolConstraintError(String message) {
        String normalized = message == null ? "" : message.toLowerCase();
        return normalized.contains("invalid symbol")
                || normalized.contains("unknown symbol")
                || normalized.contains("status code 404")
                || normalized.contains("not found")
                || normalized.contains("invalid request");
    }

    private String abbreviateError(String message) {
        if (message == null || message.isBlank()) {
            return "";
        }
        if (message.length() <= 240) {
            return message;
        }
        return message.substring(0, 240) + "...";
    }

    /**
     * 清除所有运行时状态（在服务关闭时由 DataCollectorService 调用）。
     */
    public void clearAllState() {
        preferredEndpointBySymbol.clear();
        endpointPenaltyUntilBySymbol.clear();
        endpointPenaltyUntilGlobal.clear();
        reconnectFailuresBySymbol.clear();
        nextRetryAtBySymbol.clear();
        staleCyclesBySymbol.clear();
        sourceSuppressedUntilByStdSymbol.clear();
        log.info("BinanceEndpointManager: all runtime state cleared.");
    }
}
