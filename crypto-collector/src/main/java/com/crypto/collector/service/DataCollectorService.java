package com.crypto.collector.service;

import com.crypto.collector.client.BinanceWebSocketClient;
import com.crypto.collector.client.BybitWebSocketClient;
import com.crypto.collector.client.OkxWebSocketClient;
import com.crypto.collector.client.WebSocketConnectionStability;
import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import com.crypto.common.entity.TradeEvent;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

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
    private final SubscriptionSwitcher      subscriptionSwitcher;
    private final OkxClientFactory          okxClientFactory;
    private final BinanceClientFactory      binanceClientFactory;
    private final BybitClientFactory        bybitClientFactory;
    private final RedisTemplate<String, Object> redisTemplate;

    @Value("${collector.source-health.reconnect-stale-ms:120000}")
    private long sourceReconnectStaleMs;
    @Value("${collector.load-shedding.enabled:true}")
    private boolean loadSheddingEnabled;
    @Value("${collector.load-shedding.activation-ms:30000}")
    private long loadSheddingActivationMs;
    @Value("${collector.load-shedding.recovery-ms:120000}")
    private long loadSheddingRecoveryMs;
    @Value("${collector.load-shedding.core-symbols:BTC-USDT,ETH-USDT}")
    private List<String> loadSheddingCoreSymbols;

    // ── WebSocket client registry ─────────────────────────────────────────────

    private final Map<String, OkxWebSocketClient>     clientMap        = new ConcurrentHashMap<>();
    private final Map<String, BinanceWebSocketClient> binanceClientMap = new ConcurrentHashMap<>();
    private volatile BybitWebSocketClient             bybitClient;
    private final Set<String> trackedSymbols = ConcurrentHashMap.newKeySet();

    private volatile List<String> configuredOkxSymbols = List.of();
    private volatile List<String> configuredBinanceSymbols = List.of();
    private volatile List<String> configuredBybitSymbols = List.of();
    private volatile List<String> activeOkxSymbols = List.of();
    private volatile List<String> activeBinanceSymbols = List.of();
    private volatile List<String> activeBybitSymbols = List.of();
    private final AtomicBoolean loadSheddingActive = new AtomicBoolean(false);
    private final AtomicLong pressureModeSinceMs = new AtomicLong(0L);
    private final AtomicLong recoveryModeSinceMs = new AtomicLong(0L);

    /** 非 Spring 管理的守护线程，在 @PostConstruct 中构造并启动。*/
    private CollectorMonitorDaemon monitorDaemon;

    // ── Constructor ───────────────────────────────────────────────────────────

    @Autowired
    public DataCollectorService(
            OkxApiProperties okxApiProperties,
            BinanceProperties binanceProperties,
            BybitProperties bybitProperties,
            BinanceEndpointManager binanceEndpointManager,
            SourceHealthService sourceHealthService,
            SymbolMappingClient symbolMappingClient,
            TradeEventProcessor tradeEventProcessor,
            RedisTemplate<String, Object> redisTemplate) {
        this(
                okxApiProperties,
                binanceProperties,
                bybitProperties,
                binanceEndpointManager,
                sourceHealthService,
                symbolMappingClient,
                tradeEventProcessor,
                redisTemplate,
                null,
                null,
                null,
                null);
    }

    DataCollectorService(
            OkxApiProperties okxApiProperties,
            BinanceProperties binanceProperties,
            BybitProperties bybitProperties,
            BinanceEndpointManager binanceEndpointManager,
            SourceHealthService sourceHealthService,
            SymbolMappingClient symbolMappingClient,
            TradeEventProcessor tradeEventProcessor,
            RedisTemplate<String, Object> redisTemplate,
            SubscriptionSwitcher subscriptionSwitcher) {
        this(
                okxApiProperties,
                binanceProperties,
                bybitProperties,
                binanceEndpointManager,
                sourceHealthService,
                symbolMappingClient,
                tradeEventProcessor,
                redisTemplate,
                subscriptionSwitcher,
                null,
                null,
                null);
    }

    DataCollectorService(
            OkxApiProperties okxApiProperties,
            BinanceProperties binanceProperties,
            BybitProperties bybitProperties,
            BinanceEndpointManager binanceEndpointManager,
            SourceHealthService sourceHealthService,
            SymbolMappingClient symbolMappingClient,
            TradeEventProcessor tradeEventProcessor,
            RedisTemplate<String, Object> redisTemplate,
            SubscriptionSwitcher subscriptionSwitcher,
            OkxClientFactory okxClientFactory,
            BinanceClientFactory binanceClientFactory,
            BybitClientFactory bybitClientFactory) {
        this.okxApiProperties       = okxApiProperties;
        this.binanceProperties      = binanceProperties;
        this.bybitProperties        = bybitProperties;
        this.binanceEndpointManager = binanceEndpointManager;
        this.sourceHealthService    = sourceHealthService;
        this.symbolMappingClient    = symbolMappingClient;
        this.tradeEventProcessor    = tradeEventProcessor;
        this.redisTemplate          = redisTemplate;
        this.subscriptionSwitcher   = subscriptionSwitcher == null
                ? new DefaultSubscriptionSwitcher()
                : subscriptionSwitcher;
        this.okxClientFactory = okxClientFactory == null ? OkxWebSocketClient::new : okxClientFactory;
        this.binanceClientFactory = binanceClientFactory == null ? BinanceWebSocketClient::new : binanceClientFactory;
        this.bybitClientFactory = bybitClientFactory == null ? BybitWebSocketClient::new : bybitClientFactory;
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    /**
     * 服务初始化：建立全部交易所 WebSocket 连接，然后启动 CollectorMonitorDaemon。
     */
    @PostConstruct
    public void init() {
        log.info("Initializing Data Collector Service...");
        symbolMappingClient.refreshMappings();
        sourceHealthService.setTrackedSymbols(trackedSymbols);

        configuredOkxSymbols = normalizeOkxSymbols(resolveSymbols("okx", okxApiProperties.getSymbols()));
        configuredBinanceSymbols = normalizeBinanceSymbols(resolveSymbols("binance", binanceProperties.getSymbols()));
        configuredBybitSymbols = normalizeStdSymbols(resolveSymbols("bybit", bybitProperties.getSymbols()));
        activeOkxSymbols = configuredOkxSymbols;
        activeBinanceSymbols = configuredBinanceSymbols;
        activeBybitSymbols = configuredBybitSymbols;
        refreshTrackedSymbols();
        List<List<String>> okxGroups = buildOkxConnectionGroups(activeOkxSymbols);
        List<List<String>> binanceGroups = buildBinanceConnectionGroups(activeBinanceSymbols);
        log.info("Collector symbol plan: okxSymbols={}, okxGroups={}, binanceSymbols={}, binanceGroups={}, bybitSymbols={}",
                activeOkxSymbols, okxGroups.size(), activeBinanceSymbols, binanceGroups.size(), activeBybitSymbols);

        for (List<String> group : okxGroups) {
            try { connectToOkxGroup(group); }
            catch (Exception e) { log.error("OKX group connect failed {}: {}", group, e.getMessage(), e); }
        }
        if (binanceProperties.isEnabled()) {
            for (List<String> group : binanceGroups) {
                try { connectToBinanceGroup(group); }
                catch (Exception e) { log.error("Binance group connect failed {}: {}", group, e.getMessage()); }
            }
        }
        if (bybitProperties.isEnabled() && !activeBybitSymbols.isEmpty()) {
            try { connectToBybit(activeBybitSymbols); }
            catch (Exception e) { log.error("Bybit connect failed: {}", e.getMessage()); }
        }

        sourceHealthService.refreshExpectedSourceCoverageBaseline(activeOkxSymbols, activeBinanceSymbols, activeBybitSymbols);
        log.info("Collector initialized — okxConnections={}, okxSymbols={}, binanceConnections={}, binanceSymbols={}, bybit={}",
                uniqueClientCount(clientMap.values()),
                clientMap.size(),
                uniqueClientCount(binanceClientMap.values()),
                binanceClientMap.size(),
                bybitClient != null && bybitClient.isOpen());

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
        new LinkedHashSet<>(clientMap.values()).forEach(c -> { try { c.close(); } catch (Exception ignore) { /* ignore */ } });
        new LinkedHashSet<>(binanceClientMap.values()).forEach(c -> { try { c.close(); } catch (Exception ignore) { /* ignore */ } });
        if (bybitClient != null) { try { bybitClient.close(); } catch (Exception ignore) { /* ignore */ } }
        clientMap.clear();
        binanceClientMap.clear();
        binanceEndpointManager.clearAllState();
        bybitClient = null;
        trackedSymbols.clear();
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
        connectToBybit(symbols, true);
    }

    @Override
    public List<String> getActiveOkxSymbols() {
        return activeOkxSymbols;
    }

    @Override
    public List<String> getActiveBinanceSymbols() {
        return activeBinanceSymbols;
    }

    @Override
    public List<String> getActiveBybitSymbols() {
        return activeBybitSymbols;
    }

    @Override
    public List<String> resolveOkxReconnectGroup(String symbol) {
        return resolveOkxGroupSymbols(symbol);
    }

    @Override
    public List<String> resolveBinanceReconnectGroup(String symbol) {
        return resolveBinanceGroupSymbols(symbol);
    }

    @Override
    public void reconcileLoadShedding() {
        reconcileLoadSheddingState();
    }

    @Override
    public boolean isOkxClientOpen(String symbol) {
        OkxWebSocketClient c = clientMap.get(normalizeOkxSymbol(symbol));
        return c != null && c.isOpen();
    }

    @Override
    public boolean isOkxClientClosed(String symbol) {
        OkxWebSocketClient c = clientMap.get(normalizeOkxSymbol(symbol));
        return c != null && c.isClosed();
    }

    @Override
    public boolean isBinanceClientOpen(String symbol) {
        BinanceWebSocketClient c = binanceClientMap.get(binanceEndpointManager.normalizeBinanceSubscriptionSymbol(symbol));
        return c != null && c.isOpen();
    }

    @Override
    public boolean isBinanceClientClosed(String symbol) {
        BinanceWebSocketClient c = binanceClientMap.get(binanceEndpointManager.normalizeBinanceSubscriptionSymbol(symbol));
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
        int okxConnectionCount = uniqueClientCount(clientMap.values());
        int binanceConnectionCount = uniqueClientCount(binanceClientMap.values());
        int bybitCount = isBybitOpen() ? 1 : 0;
        status.put("totalConnections",  okxConnectionCount + binanceConnectionCount + bybitCount);
        status.put("okxSymbolCount", clientMap.size());
        status.put("okxConnectionGroups", okxConnectionCount);
        status.put("binanceSymbolCount", binanceClientMap.size());
        status.put("binanceConnectionGroups", binanceConnectionCount);
        status.put("loadSheddingEnabled", loadSheddingEnabled);
        status.put("loadSheddingActive", loadSheddingActive.get());
        status.put("activeOkxSymbols", activeOkxSymbols);
        status.put("activeBinanceSymbols", activeBinanceSymbols);
        status.put("activeBybitSymbols", activeBybitSymbols);
        status.put("messagesProcessed", tradeEventProcessor.getMessageCount().get());
        status.put("ingressQueueDepth", tradeEventProcessor.getIngressQueueDepth());
        status.put("ingressQueueCapacity", tradeEventProcessor.getIngressQueueCapacity());
        status.put("ingressPressureRatio", tradeEventProcessor.getIngressPressureRatio());
        status.put("ingressPressureMode", tradeEventProcessor.isIngressPressureMode());
        status.put("droppedEvents", tradeEventProcessor.getDroppedEventCount());
        status.put("throttledEvents", tradeEventProcessor.getThrottledEventCount());
        status.put("coalescedEvents", tradeEventProcessor.getCoalescedEventCount());
        status.put("eventsDrained", tradeEventProcessor.getProcessedEventCount());
        status.put("hotKeys", tradeEventProcessor.getIngressHotKeySnapshot());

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
        connectToOkxGroup(resolveOkxGroupSymbols(symbol), true);
    }

    private synchronized void connectToBinanceSymbol(String symbol) throws URISyntaxException {
        connectToBinanceGroup(resolveBinanceGroupSymbols(symbol), true);
    }

    private synchronized void connectToBybit(List<String> symbols) throws URISyntaxException {
        connectToBybit(symbols, false);
    }

    private synchronized void connectToBybit(List<String> symbols, boolean forceReconnect) throws URISyntaxException {
        List<String> targetSymbols = normalizeStdSymbols(symbols);
        if (targetSymbols.isEmpty()) {
            return;
        }
        BybitWebSocketClient existing = bybitClient;
        if (!forceReconnect && existing != null && existing.isOpen()) {
            return;
        }
        String baseUrl = bybitProperties.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "wss://stream.bybit.com/v5/public/spot";
        }
        BybitWebSocketClient client = bybitClientFactory.create(
                new URI(baseUrl), targetSymbols, tradeEventProcessor::process);
        try {
            client.connectBlocking();
            if (!WebSocketConnectionStability.remainsOpen(client)) {
                throw new IllegalStateException(
                        "Connection not stable post-handshake, state=" + client.getReadyState());
            }
            bybitClient = client;
            closeBybitClientQuietly(existing, client);
            log.info("Bybit connected with {} symbols", targetSymbols.size());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            closeBybitClientQuietly(client, existing);
            log.error("Interrupted while connecting Bybit");
        } catch (RuntimeException e) {
            closeBybitClientQuietly(client, existing);
            throw e;
        }
    }

    // ── Utility (package‑private for tests) ───────────────────────────────────

    static double computeMessagesPerSecond(long prevCount, long curCount, long prevMs, long curMs) {
        long dCount = curCount - prevCount;
        long dMs    = curMs    - prevMs;
        return (dCount <= 0 || dMs <= 0) ? 0.0d : (dCount * 1000.0d) / dMs;
    }

    static List<List<String>> partitionSymbols(List<String> symbols, int batchSize) {
        int size = Math.max(1, batchSize);
        List<String> normalized = new ArrayList<>();
        if (symbols != null) {
            for (String symbol : symbols) {
                if (symbol == null) {
                    continue;
                }
                String trimmed = symbol.trim();
                if (!trimmed.isEmpty() && !normalized.contains(trimmed)) {
                    normalized.add(trimmed);
                }
            }
        }
        if (normalized.isEmpty()) {
            return List.of();
        }
        List<List<String>> groups = new ArrayList<>();
        for (int i = 0; i < normalized.size(); i += size) {
            groups.add(List.copyOf(normalized.subList(i, Math.min(normalized.size(), i + size))));
        }
        return List.copyOf(groups);
    }

    static List<String> selectLoadSheddingSymbols(List<String> configuredSymbols, List<String> coreSymbols) {
        if (configuredSymbols == null || configuredSymbols.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> selected = new LinkedHashSet<>();
        Set<String> configured = new LinkedHashSet<>(configuredSymbols);
        if (coreSymbols != null) {
            for (String coreSymbol : coreSymbols) {
                if (configured.contains(coreSymbol)) {
                    selected.add(coreSymbol);
                }
            }
        }
        if (selected.isEmpty()) {
            selected.add(configuredSymbols.get(0));
        }
        return List.copyOf(selected);
    }

    static LoadSheddingDecision evaluateLoadSheddingTransition(
            boolean enabled,
            boolean currentlyActive,
            boolean pressureMode,
            long nowMs,
            long pressureSinceMs,
            long recoverySinceMs,
            long activationMs,
            long recoveryMs) {
        if (!enabled) {
            return new LoadSheddingDecision(
                    0L,
                    nowMs,
                    currentlyActive ? LoadSheddingAction.RESTORE_FULL : LoadSheddingAction.NOOP,
                    "disabled");
        }

        if (pressureMode) {
            long nextPressureSince = pressureSinceMs <= 0L ? nowMs : pressureSinceMs;
            boolean shouldActivate = !currentlyActive && (nowMs - nextPressureSince) >= Math.max(1_000L, activationMs);
            return new LoadSheddingDecision(
                    nextPressureSince,
                    0L,
                    shouldActivate ? LoadSheddingAction.ACTIVATE_REDUCED : LoadSheddingAction.NOOP,
                    "ingress_pressure");
        }

        long nextRecoverySince = recoverySinceMs <= 0L ? nowMs : recoverySinceMs;
        boolean shouldRecover = currentlyActive && (nowMs - nextRecoverySince) >= Math.max(5_000L, recoveryMs);
        return new LoadSheddingDecision(
                0L,
                nextRecoverySince,
                shouldRecover ? LoadSheddingAction.RESTORE_FULL : LoadSheddingAction.NOOP,
                "pressure_recovered");
    }

    static Set<String> buildTrackedSymbolsSnapshot(
            Collection<String> okxSymbols,
            Collection<String> bybitSymbols,
            Collection<String> binanceSymbols,
            Function<String, String> binanceStdResolver) {
        LinkedHashSet<String> tracked = new LinkedHashSet<>();
        addAllNormalized(tracked, okxSymbols, Function.identity());
        addAllNormalized(tracked, bybitSymbols, BinanceEndpointManager::normalizeToStdSymbol);
        addAllNormalized(tracked, binanceSymbols, symbol -> {
            String resolved = binanceStdResolver == null ? null : binanceStdResolver.apply(symbol);
            if (resolved != null && !resolved.isBlank()) {
                return resolved;
            }
            return BinanceEndpointManager.normalizeToStdSymbol(symbol);
        });
        return tracked;
    }

    private List<String> resolveSymbols(String exchange, List<String> fallback) {
        List<String> mapped = symbolMappingClient.getSourceSymbols(exchange);
        return (mapped != null && !mapped.isEmpty()) ? mapped
                : (fallback == null ? List.of() : fallback);
    }

    private synchronized void connectToOkxGroup(List<String> symbols) throws URISyntaxException {
        connectToOkxGroup(symbols, false);
    }

    private synchronized void connectToOkxGroup(List<String> symbols, boolean forceReconnect) throws URISyntaxException {
        List<String> groupSymbols = normalizeOkxSymbols(symbols);
        if (groupSymbols.isEmpty()) {
            return;
        }
        OkxWebSocketClient existing = clientMap.get(groupSymbols.get(0));
        boolean sharedGroupHealthy = isSharedClientHealthy(clientMap, groupSymbols, existing);
        if (!forceReconnect && sharedGroupHealthy) {
            return;
        }
        log.info("Connecting OKX {} for group {}", okxApiProperties.getWsUrl(), groupSymbols);
        OkxWebSocketClient client = okxClientFactory.create(
                new URI(okxApiProperties.getWsUrl()), groupSymbols, tradeEventProcessor::process);
        try {
            client.connectBlocking();
            if (!WebSocketConnectionStability.remainsOpen(client)) {
                throw new IllegalStateException(
                        "Connection not stable post-handshake, state=" + client.getReadyState());
            }
            replaceSharedMappings(clientMap, groupSymbols, groupSymbols, client);
            log.info("OKX WebSocket connected for group: {}", groupSymbols);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while connecting OKX group {}", groupSymbols);
        }
    }

    private synchronized void connectToBinanceGroup(List<String> symbols) throws URISyntaxException {
        connectToBinanceGroup(symbols, false);
    }

    private synchronized void connectToBinanceGroup(List<String> symbols, boolean forceReconnect) throws URISyntaxException {
        List<String> groupSymbols = normalizeBinanceSymbols(symbols);
        if (groupSymbols.isEmpty()) {
            return;
        }
        List<String> connectableSymbols = new ArrayList<>();
        for (String symbol : groupSymbols) {
            if (binanceEndpointManager.isReconnectBackoffActive(symbol)) {
                if (log.isDebugEnabled()) {
                    log.debug("Binance backoff active for {} ({}ms remaining)",
                            symbol, binanceEndpointManager.remainingReconnectBackoffMs(symbol));
                }
                continue;
            }
            connectableSymbols.add(symbol);
        }
        if (connectableSymbols.isEmpty()) {
            return;
        }
        BinanceWebSocketClient existing = binanceClientMap.get(connectableSymbols.get(0));
        boolean sharedGroupHealthy = isSharedClientHealthy(binanceClientMap, connectableSymbols, existing);
        if (!forceReconnect && sharedGroupHealthy) {
            return;
        }

        Exception lastError = null;
        for (String endpoint : binanceEndpointManager.buildEndpointCandidatesForSymbol(connectableSymbols.get(0))) {
            boolean endpointAllowed = connectableSymbols.stream()
                    .allMatch(symbol -> binanceEndpointManager.isEndpointAllowedForSymbol(symbol, endpoint));
            if (!endpointAllowed) {
                continue;
            }
            String wsUrl = binanceEndpointManager.buildWsUrl(endpoint, connectableSymbols);
            BinanceWebSocketClient client = binanceClientFactory.create(
                    new URI(wsUrl), connectableSymbols, tradeEventProcessor::process);
            try {
                log.info("Connecting Binance {} for group {} (pausedSymbols={})", wsUrl, connectableSymbols, groupSymbols.size() - connectableSymbols.size());
                client.connectBlocking();
                if (!WebSocketConnectionStability.remainsOpen(client)) {
                    throw new IllegalStateException(
                            "Connection not stable post-handshake, state=" + client.getReadyState());
                }
                replaceSharedMappings(binanceClientMap, groupSymbols, connectableSymbols, client);
                connectableSymbols.forEach(symbol -> binanceEndpointManager.markEndpointSuccess(symbol, endpoint));
                log.info("Binance connected: {} via {}", connectableSymbols, endpoint);
                return;
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted connecting Binance group " + connectableSymbols, ie);
            } catch (Exception e) {
                lastError = e;
                for (String symbol : connectableSymbols) {
                    binanceEndpointManager.markEndpointFailure(symbol, endpoint, e);
                }
                log.warn("Binance endpoint {} failed for group {}: {}", endpoint, connectableSymbols, e.getMessage());
                try { client.close(); } catch (Exception ignore) { /* ignore */ }
            }
        }
        connectableSymbols.forEach(binanceEndpointManager::scheduleReconnectBackoff);
        throw new IllegalStateException("Binance connect failed for group " + connectableSymbols + " on all endpoints", lastError);
    }

    private List<List<String>> buildOkxConnectionGroups(List<String> symbols) {
        return partitionSymbols(normalizeOkxSymbols(symbols), Math.max(1, okxApiProperties.getSubscriptionBatchSize()));
    }

    private List<List<String>> buildBinanceConnectionGroups(List<String> symbols) {
        return partitionSymbols(normalizeBinanceSymbols(symbols), Math.max(1, binanceProperties.getConnectionBatchSize()));
    }

    private List<String> resolveOkxGroupSymbols(String symbol) {
        return resolveReconnectGroup(
                normalizeOkxSymbol(symbol),
                activeOkxSymbols == null || activeOkxSymbols.isEmpty() ? configuredOkxSymbols : activeOkxSymbols,
                Math.max(1, okxApiProperties.getSubscriptionBatchSize()));
    }

    private List<String> resolveBinanceGroupSymbols(String symbol) {
        return resolveReconnectGroup(
                binanceEndpointManager.normalizeBinanceSubscriptionSymbol(symbol),
                activeBinanceSymbols == null || activeBinanceSymbols.isEmpty() ? configuredBinanceSymbols : activeBinanceSymbols,
                Math.max(1, binanceProperties.getConnectionBatchSize()));
    }

    static List<String> resolveReconnectGroup(String symbol, List<String> activeSymbols, int batchSize) {
        return resolveGroupForSymbol(symbol, partitionSymbols(activeSymbols, batchSize));
    }

    static List<String> resolveGroupForSymbol(String symbol, List<List<String>> groups) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        for (List<String> group : groups) {
            if (group.contains(symbol)) {
                return group;
            }
        }
        return List.of(symbol);
    }

    private List<String> normalizeOkxSymbols(List<String> symbols) {
        return normalizeSymbols(symbols, this::normalizeOkxSymbol);
    }

    private List<String> normalizeBinanceSymbols(List<String> symbols) {
        return normalizeSymbols(symbols, binanceEndpointManager::normalizeBinanceSubscriptionSymbol);
    }

    private List<String> normalizeSymbols(List<String> symbols, Function<String, String> normalizer) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String symbol : symbols) {
            String value = normalizer.apply(symbol);
            if (value != null && !value.isBlank()) {
                normalized.add(value);
            }
        }
        return List.copyOf(normalized);
    }

    private String normalizeOkxSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return "";
        }
        return com.crypto.common.utils.SymbolUtils.normalizeSymbol(symbol.trim());
    }

    private void closeOkxGroupMappings(List<String> groupSymbols) {
        closeSharedMappings(clientMap, groupSymbols);
    }

    private void closeBinanceGroupMappings(List<String> groupSymbols) {
        closeSharedMappings(binanceClientMap, groupSymbols);
    }

    private <T extends org.java_websocket.client.WebSocketClient> void closeSharedMappings(Map<String, T> mapping, List<String> groupSymbols) {
        Set<T> clientsToClose = new LinkedHashSet<>();
        for (String symbol : groupSymbols) {
            T existing = mapping.remove(symbol);
            if (existing != null) {
                clientsToClose.add(existing);
            }
        }
        clientsToClose.forEach(client -> {
            try { client.close(); } catch (Exception ignore) { /* ignore */ }
        });
    }

    private <T extends org.java_websocket.client.WebSocketClient> boolean isSharedClientHealthy(
            Map<String, T> mapping,
            List<String> groupSymbols,
            T expectedClient) {
        return expectedClient != null
                && expectedClient.isOpen()
                && groupSymbols.stream().allMatch(symbol -> mapping.get(symbol) == expectedClient);
    }

    private <T extends org.java_websocket.client.WebSocketClient> void replaceSharedMappings(
            Map<String, T> mapping,
            List<String> symbolsToClear,
            List<String> symbolsToAssign,
            T newClient) {
        Set<T> previousClients = new LinkedHashSet<>();
        for (String symbol : symbolsToClear) {
            T existing = mapping.remove(symbol);
            if (existing != null && existing != newClient) {
                previousClients.add(existing);
            }
        }
        for (String symbol : symbolsToAssign) {
            mapping.put(symbol, newClient);
        }
        previousClients.forEach(client -> {
            try { client.close(); } catch (Exception ignore) { /* ignore */ }
        });
    }

    private int uniqueClientCount(java.util.Collection<?> clients) {
        return new LinkedHashSet<>(clients).size();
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

    private synchronized void reconcileLoadSheddingState() {
        long now = System.currentTimeMillis();
        LoadSheddingDecision decision = evaluateLoadSheddingTransition(
                loadSheddingEnabled,
                loadSheddingActive.get(),
                tradeEventProcessor.isIngressPressureMode(),
                now,
                pressureModeSinceMs.get(),
                recoveryModeSinceMs.get(),
                loadSheddingActivationMs,
                loadSheddingRecoveryMs);

        pressureModeSinceMs.set(decision.nextPressureSinceMs());
        recoveryModeSinceMs.set(decision.nextRecoverySinceMs());

        if (decision.action() == LoadSheddingAction.ACTIVATE_REDUCED) {
            applyLoadProfile(
                    selectLoadSheddingSymbols(configuredOkxSymbols, normalizeStdSymbols(loadSheddingCoreSymbols)),
                    selectLoadSheddingSymbols(configuredBinanceSymbols, normalizeBinanceSymbols(loadSheddingCoreSymbols)),
                    selectLoadSheddingSymbols(configuredBybitSymbols, normalizeStdSymbols(loadSheddingCoreSymbols)),
                    true,
                    decision.reason());
        } else if (decision.action() == LoadSheddingAction.RESTORE_FULL) {
            applyLoadProfile(configuredOkxSymbols, configuredBinanceSymbols, configuredBybitSymbols, false, decision.reason());
        }
    }

    private void applyLoadProfile(
            List<String> nextOkxSymbols,
            List<String> nextBinanceSymbols,
            List<String> nextBybitSymbols,
            boolean activateLoadShedding,
            String reason) {
        List<String> normalizedOkx = normalizeOkxSymbols(nextOkxSymbols);
        List<String> normalizedBinance = normalizeBinanceSymbols(nextBinanceSymbols);
        List<String> normalizedBybit = normalizeStdSymbols(nextBybitSymbols);
        LoadProfileState previousState = new LoadProfileState(
                activeOkxSymbols,
                activeBinanceSymbols,
                activeBybitSymbols,
                loadSheddingActive.get());
        boolean changed = !normalizedOkx.equals(activeOkxSymbols)
                || !normalizedBinance.equals(activeBinanceSymbols)
                || !normalizedBybit.equals(activeBybitSymbols)
                || loadSheddingActive.get() != activateLoadShedding;
        if (!changed) {
            return;
        }

        log.warn("Collector load profile switching: reason={}, loadSheddingActive={}, okx {} -> {}, binance {} -> {}, bybit {} -> {}",
                reason,
                activateLoadShedding,
                activeOkxSymbols,
                normalizedOkx,
                activeBinanceSymbols,
                normalizedBinance,
                activeBybitSymbols,
                normalizedBybit);

        try {
            switchSubscriptions(normalizedOkx, normalizedBinance, normalizedBybit);
            commitLoadProfile(normalizedOkx, normalizedBinance, normalizedBybit, activateLoadShedding);
        } catch (Exception e) {
            log.error("Collector load profile switch failed: reason={}, err={}", reason, e.getMessage(), e);
            rollbackLoadProfile(previousState, reason, e);
        }
    }

    private void switchSubscriptions(
            List<String> okxSymbols,
            List<String> binanceSymbols,
            List<String> bybitSymbols) throws URISyntaxException {
        subscriptionSwitcher.rebuildOkx(okxSymbols);
        subscriptionSwitcher.rebuildBinance(binanceSymbols);
        subscriptionSwitcher.rebuildBybit(bybitSymbols);
    }

    private void commitLoadProfile(
            List<String> okxSymbols,
            List<String> binanceSymbols,
            List<String> bybitSymbols,
            boolean activateLoadShedding) {
        activeOkxSymbols = okxSymbols;
        activeBinanceSymbols = binanceSymbols;
        activeBybitSymbols = bybitSymbols;
        loadSheddingActive.set(activateLoadShedding);
        refreshTrackedSymbols();
        sourceHealthService.refreshExpectedSourceCoverageBaseline(activeOkxSymbols, activeBinanceSymbols, activeBybitSymbols);
    }

    private void rollbackLoadProfile(LoadProfileState previousState, String reason, Exception originalError) {
        try {
            switchSubscriptions(
                    previousState.okxSymbols(),
                    previousState.binanceSymbols(),
                    previousState.bybitSymbols());
            commitLoadProfile(
                    previousState.okxSymbols(),
                    previousState.binanceSymbols(),
                    previousState.bybitSymbols(),
                    previousState.loadSheddingActive());
            log.warn("Collector load profile rollback succeeded: reason={}, loadSheddingActive={}",
                    reason, previousState.loadSheddingActive());
        } catch (Exception rollbackError) {
            log.error(
                    "Collector load profile rollback failed after switch error: reason={}, originalErr={}, rollbackErr={}",
                    reason,
                    originalError.getMessage(),
                    rollbackError.getMessage(),
                    rollbackError);
        }
    }

    private void rebuildOkxSubscriptions(List<String> targetSymbols) throws URISyntaxException {
        closeAllOkxClients();
        for (List<String> group : buildOkxConnectionGroups(targetSymbols)) {
            connectToOkxGroup(group);
        }
    }

    private void rebuildBinanceSubscriptions(List<String> targetSymbols) throws URISyntaxException {
        closeAllBinanceClients();
        for (List<String> group : buildBinanceConnectionGroups(targetSymbols)) {
            connectToBinanceGroup(group);
        }
    }

    private void rebuildBybitSubscriptions(List<String> targetSymbols) throws URISyntaxException {
        if (!bybitProperties.isEnabled() || targetSymbols == null || targetSymbols.isEmpty()) {
            closeBybitClientQuietly(bybitClient, null);
            bybitClient = null;
            return;
        }
        connectToBybit(targetSymbols, true);
    }

    private void closeAllOkxClients() {
        new LinkedHashSet<>(clientMap.values()).forEach(c -> { try { c.close(); } catch (Exception ignore) { /* ignore */ } });
        clientMap.clear();
    }

    private void closeAllBinanceClients() {
        new LinkedHashSet<>(binanceClientMap.values()).forEach(c -> { try { c.close(); } catch (Exception ignore) { /* ignore */ } });
        binanceClientMap.clear();
    }

    private void closeBybitClientQuietly(BybitWebSocketClient clientToClose, BybitWebSocketClient retainedClient) {
        if (clientToClose == null || clientToClose == retainedClient) {
            return;
        }
        try { clientToClose.close(); } catch (Exception ignore) { /* ignore */ }
    }

    private List<String> normalizeStdSymbols(List<String> symbols) {
        return normalizeSymbols(symbols, BinanceEndpointManager::normalizeToStdSymbol);
    }

    private void refreshTrackedSymbols() {
        trackedSymbols.clear();
        trackedSymbols.addAll(buildTrackedSymbolsSnapshot(
                activeOkxSymbols,
                activeBybitSymbols,
                activeBinanceSymbols,
                binanceEndpointManager::resolveStdSymbol));
    }

    private static void addAllNormalized(
            Set<String> target,
            Collection<String> symbols,
            Function<String, String> normalizer) {
        if (target == null || symbols == null || symbols.isEmpty() || normalizer == null) {
            return;
        }
        for (String symbol : symbols) {
            String normalized = normalizer.apply(symbol);
            if (normalized != null && !normalized.isBlank()) {
                target.add(normalized);
            }
        }
    }

    interface SubscriptionSwitcher {
        void rebuildOkx(List<String> targetSymbols) throws URISyntaxException;
        void rebuildBinance(List<String> targetSymbols) throws URISyntaxException;
        void rebuildBybit(List<String> targetSymbols) throws URISyntaxException;
    }

    interface OkxClientFactory {
        OkxWebSocketClient create(URI serverUri, List<String> symbols, Consumer<TradeEvent> messageHandler);
    }

    interface BinanceClientFactory {
        BinanceWebSocketClient create(URI serverUri, List<String> symbols, Consumer<TradeEvent> messageHandler);
    }

    interface BybitClientFactory {
        BybitWebSocketClient create(URI serverUri, List<String> symbols, Consumer<TradeEvent> messageHandler);
    }

    private final class DefaultSubscriptionSwitcher implements SubscriptionSwitcher {
        @Override
        public void rebuildOkx(List<String> targetSymbols) throws URISyntaxException {
            rebuildOkxSubscriptions(targetSymbols);
        }

        @Override
        public void rebuildBinance(List<String> targetSymbols) throws URISyntaxException {
            rebuildBinanceSubscriptions(targetSymbols);
        }

        @Override
        public void rebuildBybit(List<String> targetSymbols) throws URISyntaxException {
            rebuildBybitSubscriptions(targetSymbols);
        }
    }

    enum LoadSheddingAction {
        NOOP,
        ACTIVATE_REDUCED,
        RESTORE_FULL
    }

    record LoadSheddingDecision(
            long nextPressureSinceMs,
            long nextRecoverySinceMs,
            LoadSheddingAction action,
            String reason) {
    }

    private record LoadProfileState(
            List<String> okxSymbols,
            List<String> binanceSymbols,
            List<String> bybitSymbols,
            boolean loadSheddingActive) {
    }
}
