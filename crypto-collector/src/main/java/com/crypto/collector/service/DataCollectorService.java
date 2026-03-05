package com.crypto.collector.service;

import com.crypto.collector.client.BinanceWebSocketClient;
import com.crypto.collector.client.BybitWebSocketClient;
import com.crypto.collector.client.OkxWebSocketClient;
import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 数据采集服务（A3 重构精简编排器）
 * <p>
 * 职责：WebSocket 连接生命周期管理（OKX / Binance / Bybit）。<br>
 * 事件处理由 {@link TradeEventProcessor} 负责；<br>
 * 监控与重连由 {@link CollectorMonitorDaemon} 负责；<br>
 * Binance 端点管理由 {@link BinanceEndpointManager} 负责；<br>
 * 数据源健康度由 {@link SourceHealthService} 负责。
 * </p>
 *
 * <h3>重构说明（A3）</h3>
 * 原 DataCollectorService（1153 行）按 SRP 拆分为四个专项类：
 * TradeEventProcessor / CollectorMonitorDaemon /
 * BinanceEndpointManager / SourceHealthService，
 * 本类仅保留 WebSocket 连接编排和生命周期方法（~270 行）。
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
@Service
public class DataCollectorService implements CollectorMonitorDaemon.ReconnectDelegate {

    // ── Injected specialist services ──────────────────────────────────────────

    private final OkxApiProperties          okxApiProperties;
    private final BinanceProperties         binanceProperties;
    private final BybitProperties           bybitProperties;
    private final BinanceEndpointManager    binanceEndpointManager;
    private final SourceHealthService       sourceHealthService;
    private final SymbolMappingClient       symbolMappingClient;
    private final TradeEventProcessor       tradeEventProcessor;
    private final RedisTemplate<String, Object> redisTemplate;

    @Value("${collector.source-health.reconnect-stale-ms:120000}")
    private long sourceReconnectStaleMs;

    // ── WebSocket client registry ─────────────────────────────────────────────

    private final Map<String, OkxWebSocketClient>     clientMap        = new ConcurrentHashMap<>();
    private final Map<String, BinanceWebSocketClient> binanceClientMap = new ConcurrentHashMap<>();
    private volatile BybitWebSocketClient             bybitClient;

    /** 非 Spring 管理的守护线程，在 @PostConstruct 中构造并启动。*/
    private CollectorMonitorDaemon monitorDaemon;

    // ── Constructor ───────────────────────────────────────────────────────────

    public DataCollectorService(
            OkxApiProperties okxApiProperties,
            BinanceProperties binanceProperties,
            BybitProperties bybitProperties,
            BinanceEndpointManager binanceEndpointManager,
            SourceHealthService sourceHealthService,
            SymbolMappingClient symbolMappingClient,
            TradeEventProcessor tradeEventProcessor,
            RedisTemplate<String, Object> redisTemplate) {
        this.okxApiProperties       = okxApiProperties;
        this.binanceProperties      = binanceProperties;
        this.bybitProperties        = bybitProperties;
        this.binanceEndpointManager = binanceEndpointManager;
        this.sourceHealthService    = sourceHealthService;
        this.symbolMappingClient    = symbolMappingClient;
        this.tradeEventProcessor    = tradeEventProcessor;
        this.redisTemplate          = redisTemplate;
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    /**
     * 服务初始化：建立全部交易所 WebSocket 连接，然后启动 CollectorMonitorDaemon。
     */
    @PostConstruct
    public void init() {
        log.info("Initializing Data Collector Service...");
        symbolMappingClient.refreshMappings();

        List<String> okxSymbols     = resolveSymbols("okx",     okxApiProperties.getSymbols());
        List<String> binanceSymbols = resolveSymbols("binance", binanceProperties.getSymbols());
        List<String> bybitSymbols   = resolveSymbols("bybit",   bybitProperties.getSymbols());
        log.info("OKX symbols: {}", okxSymbols);

        if (okxSymbols != null) {
            for (String symbol : okxSymbols) {
                try { connectToSymbol(symbol.trim()); }
                catch (Exception e) { log.error("OKX connect failed {}: {}", symbol, e.getMessage(), e); }
            }
        }
        if (binanceProperties.isEnabled() && binanceSymbols != null) {
            for (String symbol : binanceSymbols) {
                try { connectToBinanceSymbol(symbol.trim()); }
                catch (Exception e) { log.error("Binance connect failed {}: {}", symbol, e.getMessage()); }
            }
        }
        if (bybitProperties.isEnabled() && bybitSymbols != null && !bybitSymbols.isEmpty()) {
            try { connectToBybit(bybitSymbols); }
            catch (Exception e) { log.error("Bybit connect failed: {}", e.getMessage()); }
        }

        sourceHealthService.refreshExpectedSourceCoverageBaseline(okxSymbols, binanceSymbols, bybitSymbols);
        log.info("Collector initialized — okx={}, binance={}, bybit={}",
                clientMap.size(), binanceClientMap.size(), bybitClient != null && bybitClient.isOpen());

        initKafkaMonitorStats();

        // 构建守护线程，传入 this 作为 ReconnectDelegate（避免循环依赖）
        monitorDaemon = new CollectorMonitorDaemon(
                okxApiProperties, binanceProperties, bybitProperties,
                sourceHealthService, symbolMappingClient, binanceEndpointManager,
                redisTemplate, this, tradeEventProcessor.getMessageCount(), sourceReconnectStaleMs);

        // 将 Kafka 统计回调注入 TradeEventProcessor（解耦循环依赖）
        tradeEventProcessor.setOnMessageSentCallback((count, now) -> monitorDaemon.onMessageSent(count, now));
        // 将 Binance 新鲜度回调注入 TradeEventProcessor
        tradeEventProcessor.setOnBinanceFresh(binanceEndpointManager::markSymbolFresh);

        monitorDaemon.start();
    }

    @PreDestroy
    public void shutdown() {
        log.info("Shutting down Data Collector Service...");
        clientMap.forEach((sym, c)        -> { try { c.close(); } catch (Exception ignore) { /* ignore */ } });
        binanceClientMap.forEach((sym, c) -> { try { c.close(); } catch (Exception ignore) { /* ignore */ } });
        if (bybitClient != null) { try { bybitClient.close(); } catch (Exception ignore) { /* ignore */ } }
        clientMap.clear();
        binanceClientMap.clear();
        binanceEndpointManager.clearAllState();
        bybitClient = null;
        log.info("Shutdown complete. Total messages: {}", tradeEventProcessor.getMessageCount().get());
    }

    // ── ReconnectDelegate implementation ──────────────────────────────────────

    @Override
    public void reconnectOkx(String symbol) throws Exception {
        connectToSymbol(symbol);
    }

    @Override
    public void reconnectBinance(String symbol) throws Exception {
        connectToBinanceSymbol(symbol);
    }

    @Override
    public void reconnectBybit(List<String> symbols) throws Exception {
        connectToBybit(symbols);
    }

    @Override
    public boolean isOkxClientOpen(String symbol) {
        OkxWebSocketClient c = clientMap.get(symbol);
        return c != null && c.isOpen();
    }

    @Override
    public boolean isOkxClientClosed(String symbol) {
        OkxWebSocketClient c = clientMap.get(symbol);
        return c != null && c.isClosed();
    }

    @Override
    public boolean isBinanceClientOpen(String symbol) {
        BinanceWebSocketClient c = binanceClientMap.get(symbol);
        return c != null && c.isOpen();
    }

    @Override
    public boolean isBinanceClientClosed(String symbol) {
        BinanceWebSocketClient c = binanceClientMap.get(symbol);
        return c != null && c.isClosed();
    }

    @Override
    public boolean isBybitOpen() {
        return bybitClient != null && bybitClient.isOpen();
    }

    @Override
    public boolean isBybitClosed() {
        return bybitClient == null || bybitClient.isClosed();
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /** 返回所有交易所连接状态（供 CollectorHealthController 使用）。*/
    public Map<String, Object> getConnectionStatus() {
        Map<String, Object> status = new ConcurrentHashMap<>();
        int bybitCount = isBybitOpen() ? 1 : 0;
        status.put("totalConnections",  clientMap.size() + binanceClientMap.size() + bybitCount);
        status.put("messagesProcessed", tradeEventProcessor.getMessageCount().get());

        Map<String, String> details = new ConcurrentHashMap<>();
        clientMap.forEach((sym, c)        -> details.put("OKX:"     + sym, c.getReadyState().toString()));
        binanceClientMap.forEach((sym, c) -> details.put("BINANCE:" + sym, c.getReadyState().toString()));
        if (bybitClient != null) {
            details.put("BYBIT", bybitClient.getReadyState().toString());
        }
        status.put("connections", details);
        return status;
    }

    // ── Private connection logic ──────────────────────────────────────────────

    private synchronized void connectToSymbol(String symbol) throws URISyntaxException {
        OkxWebSocketClient existing = clientMap.get(symbol);
        if (existing != null && existing.isOpen()) {
            return;
        }
        if (existing != null) {
            try { existing.close(); } catch (Exception ignore) { /* ignore */ }
            clientMap.remove(symbol);
        }
        log.info("Connecting OKX {} for {}", okxApiProperties.getWsUrl(), symbol);
        OkxWebSocketClient client = new OkxWebSocketClient(
                new URI(okxApiProperties.getWsUrl()), symbol, tradeEventProcessor::process);
        try {
            client.connectBlocking();
            clientMap.put(symbol, client);
            log.info("OKX WebSocket connected for: {}", symbol);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while connecting OKX {}", symbol);
        }
    }

    private synchronized void connectToBinanceSymbol(String symbol) throws URISyntaxException {
        String key = binanceEndpointManager.normalizeBinanceSubscriptionSymbol(symbol);
        if (key.isBlank()) {
            return;
        }
        if (binanceEndpointManager.isReconnectBackoffActive(key)) {
            log.debug("Binance backoff active for {} ({}ms remaining)",
                    key, binanceEndpointManager.remainingReconnectBackoffMs(key));
            return;
        }
        BinanceWebSocketClient existing = binanceClientMap.get(key);
        if (existing != null && existing.isOpen()) {
            return;
        }
        if (existing != null) {
            try { existing.close(); } catch (Exception ignore) { /* ignore */ }
            binanceClientMap.remove(key);
        }

        Exception lastError = null;
        for (String endpoint : binanceEndpointManager.buildEndpointCandidatesForSymbol(key)) {
            if (!binanceEndpointManager.isEndpointAllowedForSymbol(key, endpoint)) {
                continue;
            }
            String wsUrl = binanceEndpointManager.buildWsUrl(endpoint, key);
            BinanceWebSocketClient client = new BinanceWebSocketClient(
                    new URI(wsUrl), key, tradeEventProcessor::process);
            try {
                log.info("Connecting Binance {} for {}", wsUrl, key);
                client.connectBlocking();
                if (!client.isOpen()) {
                    throw new IllegalStateException(
                            "Connection closed post-handshake, state=" + client.getReadyState());
                }
                binanceClientMap.put(key, client);
                binanceEndpointManager.markEndpointSuccess(key, endpoint);
                log.info("Binance connected: {} via {}", key, endpoint);
                return;
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted connecting Binance " + key, ie);
            } catch (Exception e) {
                lastError = e;
                binanceEndpointManager.markEndpointFailure(key, endpoint, e);
                log.warn("Binance endpoint {} failed for {}: {}", endpoint, key, e.getMessage());
                try { client.close(); } catch (Exception ignore) { /* ignore */ }
            }
        }
        binanceEndpointManager.scheduleReconnectBackoff(key);
        throw new IllegalStateException("Binance connect failed for " + key + " on all endpoints", lastError);
    }

    private synchronized void connectToBybit(List<String> symbols) throws URISyntaxException {
        if (bybitClient != null && bybitClient.isOpen()) {
            return;
        }
        if (bybitClient != null) {
            try { bybitClient.close(); } catch (Exception ignore) { /* ignore */ }
            bybitClient = null;
        }
        String baseUrl = bybitProperties.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "wss://stream.bybit.com/v5/public/spot";
        }
        BybitWebSocketClient client = new BybitWebSocketClient(
                new URI(baseUrl), symbols, tradeEventProcessor::process);
        try {
            client.connectBlocking();
            bybitClient = client;
            log.info("Bybit connected with {} symbols", symbols.size());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while connecting Bybit");
        }
    }

    // ── Utility (package‑private for tests) ───────────────────────────────────

    static double computeMessagesPerSecond(long prevCount, long curCount, long prevMs, long curMs) {
        long dCount = curCount - prevCount;
        long dMs    = curMs    - prevMs;
        return (dCount <= 0 || dMs <= 0) ? 0.0d : (dCount * 1000.0d) / dMs;
    }

    private List<String> resolveSymbols(String exchange, List<String> fallback) {
        List<String> mapped = symbolMappingClient.getSourceSymbols(exchange);
        return (mapped != null && !mapped.isEmpty()) ? mapped
                : (fallback == null ? List.of() : fallback);
    }

    private void initKafkaMonitorStats() {
        try {
            long now = System.currentTimeMillis();
            redisTemplate.opsForValue().set("monitor:kafka:messages_received",   0L);
            redisTemplate.opsForValue().set("monitor:kafka:messages_per_second", 0.0);
            redisTemplate.opsForValue().set("monitor:kafka:last_message_time",   now);
            redisTemplate.opsForValue().set("monitor:kafka:status",              "STARTING");
        } catch (Exception e) {
            log.warn("Failed to init Kafka monitor stats: {}", e.getMessage());
        }
    }
}
