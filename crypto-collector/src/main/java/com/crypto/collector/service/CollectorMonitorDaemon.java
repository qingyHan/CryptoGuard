package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import com.crypto.common.constants.RedisKeys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 采集器监控守护线程
 * <p>
 * 每 30 秒轮询一次：
 * <ol>
 * <li>检查所有交易所 WebSocket 客户端存活状态，按需重连；</li>
 * <li>刷新 Source-Coverage 基线；</li>
 * </ol>
 * 本类是 <em>非 Spring 管理</em> 的 POJO，由 {@link DataCollectorService}
 * 在 {@code @PostConstruct} 阶段通过 {@link #start()} 启动。
 * 重连回调通过 {@link ReconnectDelegate} 接口注入，避免循环依赖。
 * </p>
 *
 */
@Slf4j
public class CollectorMonitorDaemon {

    private static final long RECONNECT_CHECK_INTERVAL_MS = 30_000L;

    /**
     * 重连操作委托接口，由 {@link DataCollectorService} 实现。
     */
    public interface ReconnectDelegate {
        void reconnectOkx(String symbol) throws Exception;
        void reconnectBinance(String symbol) throws Exception;
        void reconnectBybit() throws Exception;
        List<String> getActiveOkxSymbols();
        List<String> getActiveBinanceSymbols();
        List<String> getActiveBybitSymbols();
        List<String> resolveOkxReconnectGroup(String symbol);
        List<String> resolveBinanceReconnectGroup(String symbol);
        void reconcileLoadShedding();
        boolean isOkxClientOpen(String symbol);
        boolean isOkxClientClosed(String symbol);
        boolean isBinanceClientOpen(String symbol);
        boolean isBinanceClientClosed(String symbol);
        boolean isBybitOpen();
        boolean isBybitClosed();
    }

    // ── Dependencies ──────────────────────────────────────────────────────────

    private final BinanceProperties     binanceProperties;
    private final BybitProperties       bybitProperties;
    private final SourceHealthService   sourceHealthService;
    private final SymbolMappingClient   symbolMappingClient;
    private final BinanceEndpointManager binanceEndpointManager;
    private final StringRedisTemplate redisTemplate;
    private final ReconnectDelegate     reconnectDelegate;
    private final AtomicLong            messageCount;
    private final long                  sourceReconnectStaleMs;

    // ── Mutable stats state ───────────────────────────────────────────────────

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Thread monitorThread;

    public CollectorMonitorDaemon(
            OkxApiProperties okxApiProperties,
            BinanceProperties binanceProperties,
            BybitProperties bybitProperties,
            SourceHealthService sourceHealthService,
            SymbolMappingClient symbolMappingClient,
            BinanceEndpointManager binanceEndpointManager,
            StringRedisTemplate redisTemplate,
            ReconnectDelegate reconnectDelegate,
            AtomicLong messageCount,
            long sourceReconnectStaleMs) {
        this.binanceProperties       = binanceProperties;
        this.bybitProperties         = bybitProperties;
        this.sourceHealthService     = sourceHealthService;
        this.symbolMappingClient     = symbolMappingClient;
        this.binanceEndpointManager  = binanceEndpointManager;
        this.redisTemplate           = redisTemplate;
        this.reconnectDelegate       = reconnectDelegate;
        this.messageCount            = messageCount;
        this.sourceReconnectStaleMs  = sourceReconnectStaleMs;
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    /** 启动监控守护线程（Daemon 线程，不阻止 JVM 关闭）。*/
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(this::monitorLoop);
        t.setName("Exchange-WebSocket-Monitor");
        t.setDaemon(true);
        monitorThread = t;
        t.start();
        log.info("Exchange monitoring thread started");
    }

    public void stop() {
        running.set(false);
        Thread thread = monitorThread;
        if (thread != null) {
            thread.interrupt();
        }
    }

    // ── Monitor loop ──────────────────────────────────────────────────────────

    private void monitorLoop() {
        try {
            while (running.get() && !Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(RECONNECT_CHECK_INTERVAL_MS);
                    checkAndReconnect();
                    log.info("Total messages processed: {}", messageCount.get());
                    log.info("=========================================");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    log.error("Monitor thread error: {}", e.getMessage());
                }
            }
        } finally {
            running.set(false);
            monitorThread = null;
        }
    }

    void checkAndReconnect() {
        reconnectDelegate.reconcileLoadShedding();
        List<String> okxSymbols = reconnectDelegate.getActiveOkxSymbols();
        List<String> binanceSymbols = reconnectDelegate.getActiveBinanceSymbols();
        List<String> bybitSymbols = reconnectDelegate.getActiveBybitSymbols();

        sourceHealthService.refreshExpectedSourceCoverageBaseline(okxSymbols, binanceSymbols, bybitSymbols);
        log.info("=== Exchange WebSocket Connection Status Check ===");
        Set<String> attemptedOkxReconnectGroups = new LinkedHashSet<>();
        Set<String> attemptedBinanceReconnectGroups = new LinkedHashSet<>();

        // OKX
        if (okxSymbols != null) {
            for (String symbol : okxSymbols) {
                String key = symbol.trim();
                List<String> reconnectGroup = reconnectDelegate.resolveOkxReconnectGroup(key);
                String reconnectGroupKey = buildReconnectGroupKey("okx", reconnectGroup, key);
                if (attemptedOkxReconnectGroups.contains(reconnectGroupKey)) {
                    continue;
                }
                boolean needsReconnect = false;
                if (!reconnectDelegate.isOkxClientOpen(key)) {
                    needsReconnect = true;
                    if (reconnectDelegate.isOkxClientClosed(key)) {
                        log.warn("OKX client for {} is closed", key);
                    } else {
                        log.info("OKX client for {} is missing or connecting", key);
                    }
                } else if (sourceFreshness("okx", key) == Freshness.STALE) {
                    needsReconnect = true;
                    log.warn("OKX source stale detected for {}, reconnecting", key);
                }
                if (needsReconnect) {
                    attemptedOkxReconnectGroups.add(reconnectGroupKey);
                    try { reconnectDelegate.reconnectOkx(key); }
                    catch (Exception e) { log.error("OKX reconnect failed for {}: {}", key, e.getMessage()); }
                }
            }
        }

        // Binance
        if (binanceProperties.isEnabled() && binanceSymbols != null) {
            for (String symbol : binanceSymbols) {
                String key       = binanceEndpointManager.normalizeBinanceSubscriptionSymbol(symbol);
                String stdSymbol = binanceEndpointManager.resolveStdSymbol(key);
                List<String> reconnectGroup = reconnectDelegate.resolveBinanceReconnectGroup(key);
                String reconnectGroupKey = buildReconnectGroupKey("binance", reconnectGroup, key);
                if (attemptedBinanceReconnectGroups.contains(reconnectGroupKey)) {
                    continue;
                }
                if (binanceEndpointManager.isSourceSuppressedForSymbol(stdSymbol)) {
                    if (log.isDebugEnabled()) {
                        log.debug("Binance source suppressed for symbol={}, skip reconnect", stdSymbol);
                    }
                    continue;
                }
                boolean needsReconnect = !reconnectDelegate.isBinanceClientOpen(key)
                        || reconnectDelegate.isBinanceClientClosed(key);
                if (!needsReconnect) {
                    Freshness freshness = sourceFreshness("binance", key);
                    if (freshness == Freshness.STALE) {
                        binanceEndpointManager.markSymbolStale(key, stdSymbol);
                        needsReconnect = true;
                        log.warn("Binance source stale detected for {}, reconnecting", key);
                    } else if (freshness == Freshness.FRESH) {
                        binanceEndpointManager.resetStaleCycle(key);
                    }
                }
                if (needsReconnect) {
                    if (binanceEndpointManager.isReconnectBackoffActive(key)) {
                        if (log.isDebugEnabled()) {
                            log.debug("Binance reconnect in backoff: symbol={}, remainingMs={}",
                                    key, binanceEndpointManager.remainingReconnectBackoffMs(key));
                        }
                        continue;
                    }
                    log.info("Attempting Binance reconnect for {}", key);
                    attemptedBinanceReconnectGroups.add(reconnectGroupKey);
                    try { reconnectDelegate.reconnectBinance(key); }
                    catch (Exception e) { log.error("Binance reconnect failed for {}: {}", key, e.getMessage()); }
                }
            }
        }

        // Bybit
        if (bybitProperties.isEnabled()) {
            boolean needsReconnect = reconnectDelegate.isBybitClosed() || !reconnectDelegate.isBybitOpen();
            if (!needsReconnect && reconnectDelegate.isBybitOpen() && bybitSymbols != null && !bybitSymbols.isEmpty()) {
                boolean allStale = bybitSymbols.stream().allMatch(s -> sourceFreshness("bybit", s) == Freshness.STALE);
                if (allStale) {
                    needsReconnect = true;
                    log.warn("Bybit source stale detected for all symbols, reconnecting");
                }
            }
            if (needsReconnect) {
                try { reconnectDelegate.reconnectBybit(); }
                catch (Exception e) { log.error("Bybit reconnect failed: {}", e.getMessage()); }
            }
        }
    }

    // ── Source staleness ─────────────────────────────────────────────────────

    private Freshness sourceFreshness(String source, String sourceSymbol) {
        try {
            long lastSeen = 0L;
            String normalized = sourceSymbol == null ? "" : sourceSymbol.trim();
            if (!normalized.isBlank()) {
                String std = symbolMappingClient.mapStdSymbol(source, normalized);
                if (std != null && !std.isBlank() && !std.equals(normalized)) {
                    lastSeen = readLastSeen(RedisKeys.buildSourceLastSeenKey(source, std));
                }
                lastSeen = Math.max(lastSeen, readLastSeen(RedisKeys.buildSourceLastSeenKey(source, normalized)));
            }
            if (lastSeen == 0L) {
                lastSeen = readLastSeen(RedisKeys.buildSourceLastSeenKey(source));
            }
            long now = System.currentTimeMillis();
            if (lastSeen == 0L || lastSeen > now) {
                return Freshness.UNKNOWN;
            }
            return now - lastSeen > sourceReconnectStaleMs ? Freshness.STALE : Freshness.FRESH;
        } catch (RuntimeException failure) {
            log.debug("Source heartbeat unavailable: source={}, symbol={}, type={}",
                    source, sourceSymbol, failure.getClass().getSimpleName());
            return Freshness.UNKNOWN;
        }
    }

    private long readLastSeen(String key) {
        String value = redisTemplate.opsForValue().get(key);
        if (value == null) {
            return 0L;
        }
        long timestamp = Long.parseLong(value);
        if (timestamp <= 0L) {
            throw new IllegalArgumentException("Last-seen timestamp must be positive");
        }
        return timestamp;
    }

    private enum Freshness { FRESH, STALE, UNKNOWN }

    static String buildReconnectGroupKey(String source, List<String> reconnectGroup, String fallbackSymbol) {
        String effectiveSource = source == null ? "unknown" : source.trim().toLowerCase(Locale.ROOT);
        if (reconnectGroup == null || reconnectGroup.isEmpty()) {
            return effectiveSource + ":" + (fallbackSymbol == null ? "" : fallbackSymbol.trim());
        }
        return effectiveSource + ":" + String.join(",", reconnectGroup);
    }

}
