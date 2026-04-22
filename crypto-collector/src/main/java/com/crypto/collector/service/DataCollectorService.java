package com.crypto.collector.service;

import com.crypto.collector.client.BinanceWebSocketClient;
import com.crypto.collector.client.BybitWebSocketClient;
import com.crypto.collector.client.OkxWebSocketClient;
import com.crypto.collector.client.WebSocketConnectionStability;
import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.MonitoringUtils;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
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

    private static final String DQ_REMEDIATION_KEY = "control:collector:dq:remediation:current";
    private static final String COLLECTOR_LEADERSHIP_LOCK_KEY = "control:collector:leadership:lock";
    private static final String LEADERSHIP_VALUE_SEPARATOR = "|";
    private static final DefaultRedisScript<Long> RELEASE_LEADERSHIP_LOCK_SCRIPT;
    private static final DefaultRedisScript<Long> RENEW_LEADERSHIP_LOCK_SCRIPT;

    static {
        RELEASE_LEADERSHIP_LOCK_SCRIPT = new DefaultRedisScript<>();
        RELEASE_LEADERSHIP_LOCK_SCRIPT.setScriptText(
                "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
                        "  return redis.call('DEL', KEYS[1]) " +
                        "else " +
                        "  return 0 " +
                        "end");
        RELEASE_LEADERSHIP_LOCK_SCRIPT.setResultType(Long.class);

        RENEW_LEADERSHIP_LOCK_SCRIPT = new DefaultRedisScript<>();
        RENEW_LEADERSHIP_LOCK_SCRIPT.setScriptText(
                "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
                        "  redis.call('PSETEX', KEYS[1], ARGV[2], ARGV[3]) " +
                        "  return 1 " +
                        "else " +
                        "  return 0 " +
                        "end");
        RENEW_LEADERSHIP_LOCK_SCRIPT.setResultType(Long.class);
    }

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
    private final StringRedisTemplate stringRedisTemplate;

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
    @Value("${collector.remediation.enabled:true}")
    private boolean externalRemediationEnabled;
    @Value("${collector.leadership.enabled:true}")
    private boolean leadershipEnabled;
    @Value("${collector.leadership.lock-key:" + COLLECTOR_LEADERSHIP_LOCK_KEY + "}")
    private String leadershipLockKey = COLLECTOR_LEADERSHIP_LOCK_KEY;
    @Value("${collector.leadership.lock-ttl-ms:30000}")
    private long leadershipLockTtlMs = 30_000L;
    @Value("${collector.leadership.lock-renew-interval-ms:10000}")
    private long leadershipLockRenewIntervalMs = 10_000L;
    @Value("${collector.leadership.acquire-interval-ms:5000}")
    private long leadershipAcquireIntervalMs = 5_000L;
    @Value("${collector.leadership.instance-id:${HOSTNAME:${spring.application.name:crypto-collector}}}")
    private String leadershipInstanceId = "crypto-collector";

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
    private final AtomicBoolean ingressLoadSheddingActive = new AtomicBoolean(false);
    private final AtomicBoolean collectorRuntimeActive = new AtomicBoolean(false);
    private final AtomicBoolean leadershipActive = new AtomicBoolean(false);
    private final AtomicBoolean shutdownRequested = new AtomicBoolean(false);
    private final AtomicLong pressureModeSinceMs = new AtomicLong(0L);
    private final AtomicLong recoveryModeSinceMs = new AtomicLong(0L);
    private final AtomicLong leadershipLastRenewAtMs = new AtomicLong(0L);
    private final AtomicLong leadershipLastTransitionAtMs = new AtomicLong(0L);
    private final AtomicReference<String> leadershipStatus = new AtomicReference<>("STARTING");
    private final AtomicReference<String> leadershipReason = new AtomicReference<>("booting");
    private final AtomicReference<String> observedLeaderInstanceId = new AtomicReference<>("");
    private final AtomicReference<String> observedLeaderRunId = new AtomicReference<>("");
    private volatile DqRemediationPlan currentDqRemediation = DqRemediationPlan.inactive("not-loaded");
    private final String leadershipRunId = UUID.randomUUID().toString();
    private volatile String leadershipLockToken = "";
    private volatile Thread leadershipCoordinatorThread;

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
            RedisTemplate<String, Object> redisTemplate,
            StringRedisTemplate stringRedisTemplate) {
        this(
                okxApiProperties,
                binanceProperties,
                bybitProperties,
                binanceEndpointManager,
                sourceHealthService,
                symbolMappingClient,
                tradeEventProcessor,
                redisTemplate,
                stringRedisTemplate,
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
                null,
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
            StringRedisTemplate stringRedisTemplate,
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
                stringRedisTemplate,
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
            StringRedisTemplate stringRedisTemplate,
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
        this.stringRedisTemplate    = stringRedisTemplate;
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
        initializeSymbolPlan(false);
        startLeadershipCoordinator();
    }

    @PreDestroy
    public void shutdown() {
        log.info("Shutting down Data Collector Service...");
        shutdownRequested.set(true);
        stopLeadershipCoordinator();
        stopCollectorRuntime("shutdown");
        releaseLeadershipLeaseIfOwned("shutdown");
        updateLeadershipStatus("SHUTDOWN", "shutdown");
        log.info("Shutdown complete. Total messages: {}", tradeEventProcessor.getMessageCount().get());
    }

    private void initializeSymbolPlan(boolean refreshMappings) {
        if (refreshMappings) {
            symbolMappingClient.refreshMappings();
        }
        sourceHealthService.setTrackedSymbols(trackedSymbols);

        configuredOkxSymbols = normalizeOkxSymbols(resolveSymbols("okx", okxApiProperties.getSymbols()));
        configuredBinanceSymbols = normalizeBinanceSymbols(resolveSymbols("binance", binanceProperties.getSymbols()));
        configuredBybitSymbols = normalizeStdSymbols(resolveSymbols("bybit", bybitProperties.getSymbols()));
        activeOkxSymbols = configuredOkxSymbols;
        activeBinanceSymbols = configuredBinanceSymbols;
        activeBybitSymbols = configuredBybitSymbols;
        refreshTrackedSymbols();
    }

    private synchronized void startCollectorRuntime(String reason) {
        if (collectorRuntimeActive.get()) {
            return;
        }
        initializeSymbolPlan(true);

        List<List<String>> okxGroups = buildOkxConnectionGroups(activeOkxSymbols);
        List<List<String>> binanceGroups = buildBinanceConnectionGroups(activeBinanceSymbols);
        log.info("Starting collector runtime: reason={}, okxSymbols={}, okxGroups={}, binanceSymbols={}, binanceGroups={}, bybitSymbols={}",
                reason, activeOkxSymbols, okxGroups.size(), activeBinanceSymbols, binanceGroups.size(), activeBybitSymbols);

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
        log.info("Collector runtime ready — okxConnections={}, okxSymbols={}, binanceConnections={}, binanceSymbols={}, bybit={}",
                uniqueClientCount(clientMap.values()),
                clientMap.size(),
                uniqueClientCount(binanceClientMap.values()),
                binanceClientMap.size(),
                bybitClient != null && bybitClient.isOpen());

        initKafkaMonitorStats();

        CollectorMonitorDaemon daemon = new CollectorMonitorDaemon(
                okxApiProperties, binanceProperties, bybitProperties,
                sourceHealthService, symbolMappingClient, binanceEndpointManager,
                redisTemplate, this, tradeEventProcessor.getMessageCount(), sourceReconnectStaleMs);
        monitorDaemon = daemon;
        tradeEventProcessor.setOnMessageSentCallback((count, now) -> {
            CollectorMonitorDaemon currentDaemon = monitorDaemon;
            if (currentDaemon != null) {
                currentDaemon.onMessageSent(count, now);
            }
        });
        tradeEventProcessor.setOnBinanceFresh(binanceEndpointManager::markSymbolFresh);
        daemon.start();
        collectorRuntimeActive.set(true);
    }

    private synchronized void stopCollectorRuntime(String reason) {
        CollectorMonitorDaemon daemon = monitorDaemon;
        monitorDaemon = null;
        if (daemon != null) {
            daemon.stop();
        }
        closeAllOkxClients();
        closeAllBinanceClients();
        closeBybitClientQuietly(bybitClient, null);
        bybitClient = null;
        binanceEndpointManager.clearAllState();
        trackedSymbols.clear();
        activeOkxSymbols = List.of();
        activeBinanceSymbols = List.of();
        activeBybitSymbols = List.of();
        loadSheddingActive.set(false);
        ingressLoadSheddingActive.set(false);
        pressureModeSinceMs.set(0L);
        recoveryModeSinceMs.set(0L);
        currentDqRemediation = DqRemediationPlan.inactive(reason == null ? "runtime-stopped" : reason);
        collectorRuntimeActive.set(false);
        tradeEventProcessor.setOnMessageSentCallback(null);
        tradeEventProcessor.setOnBinanceFresh(null);
    }

    private void startLeadershipCoordinator() {
        if (!leadershipEnabled || stringRedisTemplate == null) {
            String reason = !leadershipEnabled ? "leadership-disabled" : "stringRedisTemplate-missing";
            if (leadershipEnabled && stringRedisTemplate == null) {
                log.warn("Collector leadership requested but StringRedisTemplate is unavailable, fallback to standalone runtime");
            }
            leadershipActive.set(true);
            leadershipLockToken = "";
            observeLeadershipToken(buildLeadershipToken(System.currentTimeMillis(), System.currentTimeMillis()));
            updateLeadershipStatus("STANDALONE", reason);
            startCollectorRuntime(reason);
            return;
        }
        Thread coordinator = new Thread(this::leadershipLoop, "Collector-Leadership-Coordinator");
        coordinator.setDaemon(true);
        leadershipCoordinatorThread = coordinator;
        coordinator.start();
    }

    private void stopLeadershipCoordinator() {
        Thread coordinator = leadershipCoordinatorThread;
        leadershipCoordinatorThread = null;
        if (coordinator != null) {
            coordinator.interrupt();
            if (coordinator != Thread.currentThread()) {
                try {
                    coordinator.join(2_000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void leadershipLoop() {
        while (!shutdownRequested.get() && !Thread.currentThread().isInterrupted()) {
            try {
                reconcileLeadershipOnce();
                Thread.sleep(currentLeadershipPollIntervalMs());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                updateLeadershipStatus("DEGRADED", "leadership-loop-error");
                log.error("Collector leadership loop failed: {}", e.getMessage(), e);
            }
        }
    }

    void reconcileLeadershipOnce() {
        if (shutdownRequested.get()) {
            return;
        }
        if (!leadershipEnabled || stringRedisTemplate == null) {
            if (!collectorRuntimeActive.get()) {
                startCollectorRuntime("standalone");
            }
            return;
        }
        if (leadershipActive.get()) {
            if (renewLeadershipLease()) {
                return;
            }
            leadershipActive.set(false);
            leadershipLockToken = "";
            updateLeadershipStatus("STANDBY", "ownership-lost");
            stopCollectorRuntime("ownership-lost");
            observeCurrentLeadershipLock();
            return;
        }
        if (tryAcquireLeadership()) {
            try {
                startCollectorRuntime("leadership-acquired");
            } catch (RuntimeException ex) {
                stopCollectorRuntime("leadership-start-failed");
                releaseLeadershipLeaseIfOwned("leadership-start-failed");
                throw ex;
            }
            return;
        }
        observeCurrentLeadershipLock();
        updateLeadershipStatus("STANDBY", "lock-held-by-peer");
    }

    private boolean tryAcquireLeadership() {
        try {
            long now = System.currentTimeMillis();
            String token = buildLeadershipToken(now, now);
            Boolean acquired = stringRedisTemplate.opsForValue().setIfAbsent(
                    effectiveLeadershipLockKey(),
                    token,
                    Duration.ofMillis(normalizedLeadershipLockTtlMs()));
            if (!Boolean.TRUE.equals(acquired)) {
                return false;
            }
            leadershipActive.set(true);
            leadershipLockToken = token;
            leadershipLastRenewAtMs.set(now);
            observeLeadershipToken(token);
            updateLeadershipStatus("LEADER", "acquired");
            return true;
        } catch (Exception ex) {
            updateLeadershipStatus("DEGRADED", "acquire-failed");
            log.warn("Collector leadership acquire failed: {}", ex.getMessage());
            return false;
        }
    }

    private boolean renewLeadershipLease() {
        String currentToken = leadershipLockToken;
        if (currentToken == null || currentToken.isBlank()) {
            return false;
        }
        try {
            long now = System.currentTimeMillis();
            LeadershipLockPayload currentPayload = parseLeadershipToken(currentToken);
            String renewedToken = buildLeadershipToken(
                    currentPayload == null ? now : currentPayload.acquiredAtMs(),
                    now);
            Long renewed = stringRedisTemplate.execute(
                    RENEW_LEADERSHIP_LOCK_SCRIPT,
                    List.of(effectiveLeadershipLockKey()),
                    currentToken,
                    String.valueOf(normalizedLeadershipLockTtlMs()),
                    renewedToken);
            if (!Long.valueOf(1L).equals(renewed)) {
                return false;
            }
            leadershipLockToken = renewedToken;
            leadershipLastRenewAtMs.set(now);
            observeLeadershipToken(renewedToken);
            updateLeadershipStatus("LEADER", "renewed");
            return true;
        } catch (Exception ex) {
            updateLeadershipStatus("DEGRADED", "renew-failed");
            log.warn("Collector leadership renew failed: {}", ex.getMessage());
            return false;
        }
    }

    private void releaseLeadershipLeaseIfOwned(String reason) {
        String token = leadershipLockToken;
        leadershipLockToken = "";
        leadershipActive.set(false);
        if (stringRedisTemplate != null && token != null && !token.isBlank()) {
            try {
                stringRedisTemplate.execute(
                        RELEASE_LEADERSHIP_LOCK_SCRIPT,
                        List.of(effectiveLeadershipLockKey()),
                        token);
            } catch (Exception ex) {
                log.warn("Collector leadership release failed: {}", ex.getMessage());
            }
        }
        if (reason != null && !reason.isBlank()) {
            updateLeadershipStatus("STANDBY", reason);
        }
    }

    private void observeCurrentLeadershipLock() {
        if (stringRedisTemplate == null) {
            observedLeaderInstanceId.set("");
            observedLeaderRunId.set("");
            return;
        }
        try {
            observeLeadershipToken(stringRedisTemplate.opsForValue().get(effectiveLeadershipLockKey()));
        } catch (Exception ex) {
            log.debug("Failed to observe collector leadership lock: {}", ex.getMessage());
            observedLeaderInstanceId.set("");
            observedLeaderRunId.set("");
        }
    }

    private void observeLeadershipToken(String token) {
        LeadershipLockPayload payload = parseLeadershipToken(token);
        if (payload == null) {
            observedLeaderInstanceId.set("");
            observedLeaderRunId.set("");
            return;
        }
        observedLeaderInstanceId.set(payload.instanceId());
        observedLeaderRunId.set(payload.runId());
    }

    private void updateLeadershipStatus(String nextStatus, String reason) {
        String status = nextStatus == null || nextStatus.isBlank() ? "UNKNOWN" : nextStatus.trim().toUpperCase();
        String previous = leadershipStatus.getAndSet(status);
        leadershipReason.set(reason == null ? "" : reason);
        if (!status.equals(previous)) {
            leadershipLastTransitionAtMs.set(System.currentTimeMillis());
        }
    }

    private String effectiveLeadershipLockKey() {
        return leadershipLockKey == null || leadershipLockKey.isBlank()
                ? COLLECTOR_LEADERSHIP_LOCK_KEY
                : leadershipLockKey.trim();
    }

    private long normalizedLeadershipLockTtlMs() {
        return Math.max(10_000L, leadershipLockTtlMs);
    }

    private long currentLeadershipPollIntervalMs() {
        long interval = leadershipActive.get() ? leadershipLockRenewIntervalMs : leadershipAcquireIntervalMs;
        return Math.max(1_000L, interval);
    }

    private String buildLeadershipToken(long acquiredAtMs, long updatedAtMs) {
        return String.join(
                LEADERSHIP_VALUE_SEPARATOR,
                leadershipInstanceId == null || leadershipInstanceId.isBlank() ? "crypto-collector" : leadershipInstanceId.trim(),
                leadershipRunId,
                String.valueOf(acquiredAtMs),
                String.valueOf(updatedAtMs));
    }

    static LeadershipLockPayload parseLeadershipToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String[] parts = token.split("\\Q" + LEADERSHIP_VALUE_SEPARATOR + "\\E");
        if (parts.length < 4) {
            return null;
        }
        try {
            return new LeadershipLockPayload(
                    parts[0],
                    parts[1],
                    Long.parseLong(parts[2]),
                    Long.parseLong(parts[3]));
        } catch (NumberFormatException ex) {
            return null;
        }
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
        String currentLeadershipStatus = leadershipStatus.get();
        status.put("totalConnections",  okxConnectionCount + binanceConnectionCount + bybitCount);
        status.put("okxSymbolCount", clientMap.size());
        status.put("okxConnectionGroups", okxConnectionCount);
        status.put("binanceSymbolCount", binanceClientMap.size());
        status.put("binanceConnectionGroups", binanceConnectionCount);
        status.put("loadSheddingEnabled", loadSheddingEnabled);
        status.put("loadSheddingActive", loadSheddingActive.get());
        status.put("ingressLoadSheddingActive", ingressLoadSheddingActive.get());
        status.put("activeOkxSymbols", activeOkxSymbols);
        status.put("activeBinanceSymbols", activeBinanceSymbols);
        status.put("activeBybitSymbols", activeBybitSymbols);
        status.put("dqRemediation", currentDqRemediation.toMap());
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
        status.put("leadershipEnabled", leadershipEnabled && stringRedisTemplate != null);
        status.put("leadershipStatus", currentLeadershipStatus);
        status.put("leadershipReason", leadershipReason.get());
        status.put("collectorRuntimeActive", collectorRuntimeActive.get());
        status.put("isLeader", leadershipActive.get() && collectorRuntimeActive.get());
        status.put("collectorRole", leadershipEnabled
                ? (leadershipActive.get() && collectorRuntimeActive.get() ? "LEADER" : currentLeadershipStatus)
                : "STANDALONE");
        status.put("leadershipInstanceId", leadershipInstanceId);
        status.put("leadershipRunId", leadershipRunId);
        status.put("observedLeaderInstanceId", observedLeaderInstanceId.get());
        status.put("observedLeaderRunId", observedLeaderRunId.get());
        status.put("leadershipLastRenewAt", leadershipLastRenewAtMs.get());
        status.put("leadershipLastTransitionAt", leadershipLastTransitionAtMs.get());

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
            redisTemplate.opsForValue().set("monitor:kafka:topic:" + KafkaTopics.CRYPTO_TRADES + ":messages_received", 0L);
            redisTemplate.opsForValue().set("monitor:kafka:topic:" + KafkaTopics.CRYPTO_TRADES + ":messages_per_second", "0.0");
            redisTemplate.opsForValue().set("monitor:kafka:topic:" + KafkaTopics.CRYPTO_TRADES + ":last_message_time", now);
            redisTemplate.opsForValue().set("monitor:kafka:topic:" + KafkaTopics.CRYPTO_TRADES + ":last_update_time", now);
            redisTemplate.opsForValue().set("monitor:kafka:topic:" + KafkaTopics.CRYPTO_TRADES + ":status", "STARTING");
            redisTemplate.opsForValue().set("monitor:kafka:topic:" + KafkaTopics.CRYPTO_TRADES + ":producer", "CollectorService");
        } catch (Exception e) {
            log.warn("Failed to init Kafka monitor stats: {}", e.getMessage());
        }
    }

    private synchronized void reconcileLoadSheddingState() {
        DqRemediationPlan remediationPlan = loadDqRemediationPlan();
        currentDqRemediation = remediationPlan;
        long now = System.currentTimeMillis();
        LoadSheddingDecision decision = evaluateLoadSheddingTransition(
                loadSheddingEnabled,
                ingressLoadSheddingActive.get(),
                tradeEventProcessor.isIngressPressureMode(),
                now,
                pressureModeSinceMs.get(),
                recoveryModeSinceMs.get(),
                loadSheddingActivationMs,
                loadSheddingRecoveryMs);

        pressureModeSinceMs.set(decision.nextPressureSinceMs());
        recoveryModeSinceMs.set(decision.nextRecoverySinceMs());

        boolean nextIngressLoadSheddingActive = ingressLoadSheddingActive.get();
        if (decision.action() == LoadSheddingAction.ACTIVATE_REDUCED) {
            nextIngressLoadSheddingActive = true;
        } else if (decision.action() == LoadSheddingAction.RESTORE_FULL) {
            nextIngressLoadSheddingActive = false;
        }

        List<String> nextOkxSymbols = configuredOkxSymbols;
        List<String> nextBinanceSymbols = configuredBinanceSymbols;
        List<String> nextBybitSymbols = configuredBybitSymbols;
        if (remediationPlan.active()) {
            nextOkxSymbols = applySuppressedSymbols(
                    configuredOkxSymbols,
                    remediationPlan,
                    "OKX",
                    Function.identity());
            nextBinanceSymbols = applySuppressedSymbols(
                    configuredBinanceSymbols,
                    remediationPlan,
                    "BINANCE",
                    binanceEndpointManager::resolveStdSymbol);
            nextBybitSymbols = applySuppressedSymbols(
                    configuredBybitSymbols,
                    remediationPlan,
                    "BYBIT",
                    BinanceEndpointManager::normalizeToStdSymbol);
        }

        boolean effectiveLoadShedding = nextIngressLoadSheddingActive || remediationPlan.forceLoadShedding();
        if (effectiveLoadShedding) {
            nextOkxSymbols = selectLoadSheddingSymbols(nextOkxSymbols, normalizeStdSymbols(loadSheddingCoreSymbols));
            nextBinanceSymbols = selectLoadSheddingSymbols(nextBinanceSymbols, normalizeBinanceSymbols(loadSheddingCoreSymbols));
            nextBybitSymbols = selectLoadSheddingSymbols(nextBybitSymbols, normalizeStdSymbols(loadSheddingCoreSymbols));
        }

        String reason = buildLoadProfileReason(decision, remediationPlan, nextIngressLoadSheddingActive, effectiveLoadShedding);
        applyLoadProfile(
                nextOkxSymbols,
                nextBinanceSymbols,
                nextBybitSymbols,
                effectiveLoadShedding,
                nextIngressLoadSheddingActive,
                reason);
    }

    private void applyLoadProfile(
            List<String> nextOkxSymbols,
            List<String> nextBinanceSymbols,
            List<String> nextBybitSymbols,
            boolean activateLoadShedding,
            boolean activateIngressLoadShedding,
            String reason) {
        List<String> normalizedOkx = normalizeOkxSymbols(nextOkxSymbols);
        List<String> normalizedBinance = normalizeBinanceSymbols(nextBinanceSymbols);
        List<String> normalizedBybit = normalizeStdSymbols(nextBybitSymbols);
        LoadProfileState previousState = new LoadProfileState(
                activeOkxSymbols,
                activeBinanceSymbols,
                activeBybitSymbols,
                loadSheddingActive.get(),
                ingressLoadSheddingActive.get());
        boolean changed = !normalizedOkx.equals(activeOkxSymbols)
                || !normalizedBinance.equals(activeBinanceSymbols)
                || !normalizedBybit.equals(activeBybitSymbols)
                || loadSheddingActive.get() != activateLoadShedding
                || ingressLoadSheddingActive.get() != activateIngressLoadShedding;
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
            commitLoadProfile(
                    normalizedOkx,
                    normalizedBinance,
                    normalizedBybit,
                    activateLoadShedding,
                    activateIngressLoadShedding);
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
            boolean activateLoadShedding,
            boolean activateIngressLoadShedding) {
        activeOkxSymbols = okxSymbols;
        activeBinanceSymbols = binanceSymbols;
        activeBybitSymbols = bybitSymbols;
        loadSheddingActive.set(activateLoadShedding);
        ingressLoadSheddingActive.set(activateIngressLoadShedding);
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
                    previousState.loadSheddingActive(),
                    previousState.ingressLoadSheddingActive());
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

    private DqRemediationPlan loadDqRemediationPlan() {
        if (!externalRemediationEnabled) {
            return DqRemediationPlan.inactive("disabled");
        }
        try {
            Map<String, Object> payload = toMap(redisTemplate.opsForValue().get(DQ_REMEDIATION_KEY));
            if (payload.isEmpty()) {
                return DqRemediationPlan.inactive("missing-plan");
            }
            long now = System.currentTimeMillis();
            long expireAt = MonitoringUtils.toLong(payload.get("expireAt"));
            boolean active = toBoolean(payload.get("active"))
                    && (expireAt <= 0L || expireAt > now);
            String exchange = stringValue(payload.get("exchange")).toUpperCase();
            List<String> suppressedSymbols = normalizeStdSymbols(toStringList(payload.get("suppressedSymbols")));
            return new DqRemediationPlan(
                    active,
                    stringValue(payload.get("action")),
                    stringValue(payload.get("scope")),
                    exchange,
                    suppressedSymbols,
                    toBoolean(payload.get("forceLoadShedding")) && active,
                    toBoolean(payload.get("pauseExchange")) && active,
                    stringValue(payload.get("reason")),
                    stringValue(payload.get("incidentStatus")),
                    expireAt,
                    MonitoringUtils.toLong(payload.get("updatedAt")));
        } catch (Exception ex) {
            log.warn("Failed to load DQ remediation plan: {}", ex.getMessage());
            return DqRemediationPlan.inactive("read-error");
        }
    }

    private List<String> applySuppressedSymbols(
            List<String> configuredSymbols,
            DqRemediationPlan remediationPlan,
            String exchange,
            Function<String, String> stdResolver) {
        if (!remediationPlan.active()
                || !exchange.equalsIgnoreCase(remediationPlan.exchange())) {
            return configuredSymbols == null ? List.of() : List.copyOf(configuredSymbols);
        }
        if (remediationPlan.pauseExchange()) {
            return List.of();
        }
        if (remediationPlan.suppressedSymbols().isEmpty()) {
            return configuredSymbols == null ? List.of() : List.copyOf(configuredSymbols);
        }
        LinkedHashSet<String> suppressed = new LinkedHashSet<>(normalizeStdSymbols(remediationPlan.suppressedSymbols()));
        List<String> filtered = new ArrayList<>();
        for (String symbol : configuredSymbols == null ? List.<String>of() : configuredSymbols) {
            String resolved = stdResolver == null ? null : stdResolver.apply(symbol);
            String normalizedStd = BinanceEndpointManager.normalizeToStdSymbol(resolved);
            if (normalizedStd == null || !suppressed.contains(normalizedStd)) {
                filtered.add(symbol);
            }
        }
        return List.copyOf(filtered);
    }

    private String buildLoadProfileReason(
            LoadSheddingDecision decision,
            DqRemediationPlan remediationPlan,
            boolean ingressLoadShedding,
            boolean effectiveLoadShedding) {
        List<String> reasons = new ArrayList<>();
        if (remediationPlan.active()) {
            reasons.add("dq_remediation:" + remediationPlan.action().toLowerCase());
            if (!remediationPlan.exchange().isBlank()) {
                reasons.add("exchange=" + remediationPlan.exchange());
            }
            if (!remediationPlan.reason().isBlank()) {
                reasons.add(remediationPlan.reason());
            }
        }
        if (ingressLoadShedding && decision != null) {
            reasons.add("ingress:" + decision.reason());
        } else if (!effectiveLoadShedding && decision != null) {
            reasons.add(decision.reason());
        }
        return reasons.isEmpty() ? "steady" : String.join(",", reasons);
    }

    private boolean toBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value != null && Boolean.parseBoolean(String.valueOf(value));
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private List<String> toStringList(Object value) {
        if (value instanceof List<?> list) {
            List<String> values = new ArrayList<>();
            for (Object item : list) {
                String str = stringValue(item);
                if (!str.isBlank()) {
                    values.add(str);
                }
            }
            return values;
        }
        return List.of();
    }

    private Map<String, Object> toMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new ConcurrentHashMap<>();
            map.forEach((key, item) -> {
                if (key != null) {
                    result.put(String.valueOf(key), item);
                }
            });
            return result;
        }
        return Map.of();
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
            boolean loadSheddingActive,
            boolean ingressLoadSheddingActive) {
    }

    record LeadershipLockPayload(
            String instanceId,
            String runId,
            long acquiredAtMs,
            long updatedAtMs) {
    }

    private record DqRemediationPlan(
            boolean active,
            String action,
            String scope,
            String exchange,
            List<String> suppressedSymbols,
            boolean forceLoadShedding,
            boolean pauseExchange,
            String reason,
            String incidentStatus,
            long expireAt,
            long updatedAt) {

        static DqRemediationPlan inactive(String reason) {
            return new DqRemediationPlan(
                    false,
                    "NONE",
                    "NONE",
                    "",
                    List.of(),
                    false,
                    false,
                    reason,
                    "PASS",
                    0L,
                    System.currentTimeMillis());
        }

        Map<String, Object> toMap() {
            Map<String, Object> payload = new ConcurrentHashMap<>();
            payload.put("active", active);
            payload.put("action", action);
            payload.put("scope", scope);
            payload.put("exchange", exchange);
            payload.put("suppressedSymbols", suppressedSymbols);
            payload.put("suppressedSymbolCount", suppressedSymbols == null ? 0 : suppressedSymbols.size());
            payload.put("forceLoadShedding", forceLoadShedding);
            payload.put("pauseExchange", pauseExchange);
            payload.put("reason", reason);
            payload.put("incidentStatus", incidentStatus);
            payload.put("expireAt", expireAt);
            payload.put("updatedAt", updatedAt);
            return payload;
        }
    }
}
