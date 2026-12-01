package com.crypto.collector.service;

import com.crypto.collector.client.BinanceWebSocketClient;
import com.crypto.collector.client.BybitWebSocketClient;
import com.crypto.collector.client.OkxWebSocketClient;
import com.crypto.collector.client.WebSocketConnectionStability;
import com.crypto.collector.client.WebSocketErrorClassifier;
import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.TradeEvent;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import com.crypto.common.utils.SymbolUtils;

/**
 * 数据采集服务（重构后的精简编排器）
 * <p>
 * 职责：WebSocket 连接生命周期管理（OKX / Binance / Bybit）。<br>
 * 事件处理由 {@link TradeEventProcessor} 负责；<br>
 * 监控与重连由 {@link CollectorMonitorDaemon} 负责；<br>
 * Binance 端点管理由 {@link BinanceEndpointManager} 负责；<br>
 * 数据源健康度由 {@link SourceHealthService} 负责。
 * </p>
 *
 * <h3>重构说明</h3>
 * Flink 流状态与分布式锁拆分重构：
 * 分布式锁主备协调逻辑被提取至 {@link CollectorLeadershipCoordinator}，
 * 本类只保留 WebSocket 行情物理连接生命周期管理和状态同步镜像，遵循 SRP 原则。
 *
 */
@Slf4j
@Service
public class DataCollectorService implements CollectorMonitorDaemon.ReconnectDelegate {

    private static final String DQ_REMEDIATION_KEY = "control:collector:dq:remediation:current";
    private static final String COLLECTOR_LEADERSHIP_LOCK_KEY = "control:collector:leadership:lock";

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
    private final StringRedisTemplate stringRedisTemplate;
    private volatile CollectorLoadProfileMetrics loadProfileMetrics = CollectorLoadProfileMetrics.noop();

    /**
     * 旁路盘口深度采集（独立于 trade 链路，可经 crypto.collector.depth.enabled 开关）。
     * 用 setter 可选注入，避免改动本类多个构造函数重载；仅用于注入 leadership fencing。
     */
    private DepthCollectorService depthCollectorService;

    @Autowired(required = false)
    public void setDepthCollectorService(DepthCollectorService depthCollectorService) {
        this.depthCollectorService = depthCollectorService;
    }
    private CollectorLeadershipCoordinator leadershipCoordinator;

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
    private final AtomicLong leadershipGeneration = new AtomicLong();
    private final AtomicBoolean runtimeReconcilePending = new AtomicBoolean(false);
    private final AtomicBoolean runtimeReconcileRunning = new AtomicBoolean(false);
    private volatile long runtimeGeneration = -1L;
    private volatile Thread runtimeLifecycleThread;
    private volatile String runtimeReason = "booting";
    private final AtomicLong pressureModeSinceMs = new AtomicLong(0L);
    private final AtomicLong recoveryModeSinceMs = new AtomicLong(0L);
    private final AtomicLong leadershipLastRenewAtMs = new AtomicLong(0L);
    private final AtomicLong leadershipLastTransitionAtMs = new AtomicLong(0L);
    private final AtomicReference<String> leadershipStatus = new AtomicReference<>("STARTING");
    private final AtomicReference<String> leadershipReason = new AtomicReference<>("booting");
    private final AtomicReference<String> observedLeaderInstanceId = new AtomicReference<>("");
    private final AtomicReference<String> observedLeaderRunId = new AtomicReference<>("");
    private final BybitReconnectDispatcher bybitReconnectDispatcher = new BybitReconnectDispatcher();
    private volatile DqRemediationCommand currentDqRemediation = DqRemediationCommand.inactive("not-loaded");
    private volatile Map<String, Object> loadProfileObservation = Map.of();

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
            StringRedisTemplate stringRedisTemplate,
            CollectorLoadProfileMetrics loadProfileMetrics) {
        this(
                okxApiProperties,
                binanceProperties,
                bybitProperties,
                binanceEndpointManager,
                sourceHealthService,
                symbolMappingClient,
                tradeEventProcessor,
                stringRedisTemplate,
                null,
                null,
                null,
                null);
        this.loadProfileMetrics = loadProfileMetrics;
    }

    DataCollectorService(
            OkxApiProperties okxApiProperties,
            BinanceProperties binanceProperties,
            BybitProperties bybitProperties,
            BinanceEndpointManager binanceEndpointManager,
            SourceHealthService sourceHealthService,
            SymbolMappingClient symbolMappingClient,
            TradeEventProcessor tradeEventProcessor,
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
        this.stringRedisTemplate    = stringRedisTemplate;
        this.subscriptionSwitcher   = subscriptionSwitcher == null
                ? new DefaultSubscriptionSwitcher()
                : subscriptionSwitcher;
        this.okxClientFactory = okxClientFactory == null ? OkxWebSocketClient::new : okxClientFactory;
        this.binanceClientFactory = binanceClientFactory == null ? BinanceWebSocketClient::new : binanceClientFactory;
        this.bybitClientFactory = bybitClientFactory == null ? BybitWebSocketClient::new : bybitClientFactory;
        this.leadershipCoordinator = new CollectorLeadershipCoordinator(stringRedisTemplate);

        registerLeadershipListener();
    }

    private void registerLeadershipListener() {
        leadershipCoordinator.registerListener(new LeadershipListener() {
            @Override
            public void onLeadershipAcquired(String reason) {
                requestRuntimeReconcile(reason);
            }

            @Override
            public void onLeadershipLost(String reason) {
                requestRuntimeReconcile(reason);
            }

            @Override
            public void onLeadershipHeartbeat() {
                if (!isRuntimeReady()) requestRuntimeReconcile("heartbeat");
            }

            @Override
            public void onLeadershipStatusChanged(
                    String status,
                    String reason,
                    boolean active,
                    String observedLeaderInstanceIdVal,
                    String observedLeaderRunIdVal,
                    long lastRenewAtMs,
                    long lastTransitionAtMs) {
                if (leadershipActive.getAndSet(active) != active) {
                    leadershipGeneration.incrementAndGet();
                    collectorRuntimeActive.set(false);
                }
                leadershipStatus.set(status);
                leadershipReason.set(reason);
                observedLeaderInstanceId.set(observedLeaderInstanceIdVal);
                observedLeaderRunId.set(observedLeaderRunIdVal);
                leadershipLastRenewAtMs.set(lastRenewAtMs);
                leadershipLastTransitionAtMs.set(lastTransitionAtMs);
            }
        });
    }

    /** 续租回调只投递最新意图；慢连接串行执行，连续心跳合并而不堆积任务。 */
    private void requestRuntimeReconcile(String reason) {
        if (shutdownRequested.get()) return;
        runtimeReason = reason;
        runtimeReconcilePending.set(true);
        if (!runtimeReconcileRunning.compareAndSet(false, true)) return;
        runtimeLifecycleThread = Thread.ofVirtual().name("Collector-Runtime-Lifecycle").unstarted(() -> {
            try {
                while (!shutdownRequested.get() && runtimeReconcilePending.getAndSet(false)) {
                    long generation = leadershipGeneration.get();
                    if (runtimeGeneration != generation || !leadershipActive.get()) {
                        stopCollectorRuntime(runtimeReason);
                    }
                    if (isCurrentLeadership(generation) && !collectorRuntimeActive.get()) {
                        runtimeGeneration = generation;
                        try {
                            startCollectorRuntime(runtimeReason, generation);
                        } catch (RuntimeException ex) {
                            stopCollectorRuntime("runtime-start-failed");
                            log.warn("Collector runtime start failed; retry on next heartbeat", ex);
                        }
                    }
                }
            } finally {
                runtimeReconcileRunning.set(false);
                // 处理退出循环与释放运行标志之间到达的通知，避免丢失最后一次角色变化。
                if (runtimeReconcilePending.get()) requestRuntimeReconcile(runtimeReason);
            }
        });
        runtimeLifecycleThread.start();
    }

    private boolean isCurrentLeadership(long generation) {
        return !shutdownRequested.get() && leadershipActive.get()
                && leadershipCoordinator.isLeadershipActive()
                && leadershipGeneration.get() == generation;
    }

    private boolean isRuntimeReady() {
        return collectorRuntimeActive.get() && isCurrentLeadership(runtimeGeneration);
    }

    @Autowired(required = false)
    public void setLeadershipCoordinator(CollectorLeadershipCoordinator leadershipCoordinator) {
        if (leadershipCoordinator != null) {
            // 构造与 Spring 注入共用同一监听器注册逻辑，避免两条生命周期路径漂移。
            this.leadershipCoordinator = leadershipCoordinator;
            registerLeadershipListener();
        }
    }

    @Autowired(required = false)
    void setLoadProfileMetrics(CollectorLoadProfileMetrics loadProfileMetrics) {
        if (loadProfileMetrics != null) {
            this.loadProfileMetrics = loadProfileMetrics;
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    /**
     * 服务初始化：注入写入隔离门闩并启动选举；获锁后由独立任务建立连接及监控。
     */
    @PostConstruct
    public void init() {
        log.info("Initializing Data Collector Service...");
        // 向 TradeEventProcessor 注入 fencing supplier；
        // 丢失所有权或启动代次已过期时，Kafka 写入路径自动短路。
        tradeEventProcessor.setLeadershipGate(
                () -> isCurrentLeadership(runtimeGeneration),
                () -> leadershipCoordinator.getLeadershipRunId(),
                leadershipGeneration::get);
        // depth 旁路与 trade 链路共享同一 leadership fencing，避免双写
        if (depthCollectorService != null) {
            depthCollectorService.setLeadershipGate(
                    this::isRuntimeReady);
        }
        initializeSymbolPlan(false);

        // 配置同步并启动协调器
        syncLeadershipConfig();
        leadershipCoordinator.start();
    }

    @PreDestroy
    public void shutdown() {
        log.info("Shutting down Data Collector Service...");
        shutdownRequested.set(true);
        collectorRuntimeActive.set(false);
        leadershipCoordinator.stop("shutdown");
        Thread lifecycle = runtimeLifecycleThread;
        if (lifecycle != null) lifecycle.interrupt();
        stopCollectorRuntime("shutdown");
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
    }

    private synchronized void startCollectorRuntime(String reason, long generation) {
        if (collectorRuntimeActive.get() || !isCurrentLeadership(generation)) {
            return;
        }
        currentDqRemediation = loadDqRemediationPlan();
        if (currentDqRemediation.readStatus() == DqRemediationCommand.ReadStatus.UNAVAILABLE) {
            throw new IllegalStateException("Collector startup requires a confirmed DQ control read");
        }
        initializeSymbolPlan(true);
        if (!isCurrentLeadership(generation)) return;
        currentDqRemediation = new DqRemediationCommand(currentDqRemediation.control().effectiveAt(System.currentTimeMillis()),
                currentDqRemediation.incidentLifecycleStatus(), currentDqRemediation.readStatus());
        var initialPlan = planLoadProfile(currentDqRemediation, System.currentTimeMillis());
        loadProfileMetrics.beginApplication();
        publishLoadProfileObservation();
        commitLoadProfile(new CollectorLoadProfileState(initialPlan.okxSymbols(), initialPlan.binanceSymbols(),
                initialPlan.bybitSymbols(), initialPlan.loadSheddingActive(), initialPlan.ingressLoadSheddingActive()));
        // 第一条成交现在可在连接初始化期间处理，监控初始化必须先于连接回调。
        initKafkaMonitorStats();

        List<List<String>> okxGroups = buildOkxConnectionGroups(activeOkxSymbols);
        List<List<String>> binanceGroups = buildBinanceConnectionGroups(activeBinanceSymbols);
        log.info("Starting collector runtime: reason={}, okxSymbols={}, okxGroups={}, binanceSymbols={}, binanceGroups={}, bybitSymbols={}",
                reason, activeOkxSymbols, okxGroups.size(), activeBinanceSymbols, binanceGroups.size(), activeBybitSymbols);

        Exception startupFailure = null;
        // 单源连接失败保持可重试，但不能作为已应用全部目标的回执。
        for (List<String> group : okxGroups) {
            if (!isCurrentLeadership(generation)) return;
            try { connectToOkxGroup(group); }
            catch (Exception e) { startupFailure = e; logConnectFailure("OKX", group.toString(), e); }
        }
        if (binanceProperties.isEnabled()) {
            for (List<String> group : binanceGroups) {
                if (!isCurrentLeadership(generation)) return;
                try { connectToBinanceGroup(group); }
                catch (Exception e) { startupFailure = e; logConnectFailure("Binance", group.toString(), e); }
            }
        }
        if (!isCurrentLeadership(generation)) return;
        if (bybitProperties.isEnabled() && !activeBybitSymbols.isEmpty()) {
            try { connectToBybit(activeBybitSymbols); }
            catch (Exception e) { startupFailure = e; logConnectFailure("Bybit", activeBybitSymbols.toString(), e); }
        }

        if (!isCurrentLeadership(generation)) return;
        sourceHealthService.refreshExpectedSourceCoverageBaseline(activeOkxSymbols, activeBinanceSymbols, activeBybitSymbols);
        log.info("Collector runtime ready — okxConnections={}, okxSymbols={}, binanceConnections={}, binanceSymbols={}, bybit={}",
                uniqueOpenClientCount(clientMap.values()),
                clientMap.size(),
                uniqueOpenClientCount(binanceClientMap.values()),
                binanceClientMap.size(),
                bybitClient != null && bybitClient.isOpen());

        // 若上次启动半途失败留下 daemon，先停掉避免重试时泄漏第二个 daemon
        CollectorMonitorDaemon previousDaemon = monitorDaemon;
        if (previousDaemon != null) {
            previousDaemon.stop();
            monitorDaemon = null;
        }

        CollectorMonitorDaemon daemon = new CollectorMonitorDaemon(
                okxApiProperties, binanceProperties, bybitProperties,
                sourceHealthService, symbolMappingClient, binanceEndpointManager,
                stringRedisTemplate, this, tradeEventProcessor.getMessageCount(), sourceReconnectStaleMs);
        monitorDaemon = daemon;
        tradeEventProcessor.setOnMessageSentCallback((count, now) -> {
            CollectorMonitorDaemon currentDaemon = monitorDaemon;
            if (currentDaemon != null) {
                currentDaemon.onMessageSent(count, now);
            }
        });
        tradeEventProcessor.setOnBinanceFresh(binanceEndpointManager::markSymbolFresh);
        if (isCurrentLeadership(generation)) {
            daemon.start();
            collectorRuntimeActive.set(true);
            loadProfileMetrics.record(new CollectorLoadProfileApplier.ApplyResult(true, startupFailure == null, false,
                    false, startupFailure, null, startupFailure == null ? null : CollectorLoadProfileApplier.FailureStage.TARGET_SWITCH, null));
            publishLoadProfileObservation();
        }
    }

    private synchronized void stopCollectorRuntime(String reason) {
        // 先切断运行态门闩，再关闭连接，避免 close 回调在窗口内观察到 active
        // 并触发一次无意义的快速重连。
        collectorRuntimeActive.set(false);
        loadProfileMetrics.resetRuntime();
        publishLoadProfileObservation();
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
        currentDqRemediation = DqRemediationCommand.inactive(reason == null ? "runtime-stopped" : reason);
        publishLoadProfileObservation();
        tradeEventProcessor.setOnMessageSentCallback(null);
        tradeEventProcessor.setOnBinanceFresh(null);
    }

    // ── Package visible for unit tests ────────────────────────────────────────

    void reconcileLeadershipOnce() {
        syncLeadershipConfig();
        leadershipCoordinator.reconcileLeadershipOnce();
    }

    private void syncLeadershipConfig() {
        leadershipCoordinator.configure(
                leadershipEnabled,
                leadershipLockKey,
                leadershipLockTtlMs,
                leadershipLockRenewIntervalMs,
                leadershipAcquireIntervalMs,
                leadershipInstanceId
        );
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
    public synchronized void reconnectBybit() throws Exception {
        connectToBybit(activeBybitSymbols, true);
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
        Map<String, Object> observation = loadProfileObservation;
        Map<String, Object> status = new ConcurrentHashMap<>();
        int okxConnectionCount = uniqueOpenClientCount(clientMap.values());
        int binanceConnectionCount = uniqueOpenClientCount(binanceClientMap.values());
        int bybitCount = isBybitOpen() ? 1 : 0;
        String currentLeadershipStatus = leadershipCoordinator.getLeadershipStatus();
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
        status.putAll(observation);
        status.put("messagesProcessed", tradeEventProcessor.getMessageCount().get());
        status.put("lastKafkaAckAt", tradeEventProcessor.getLastKafkaAckAtMs());
        status.put("kafkaSendFailures", tradeEventProcessor.getKafkaSendFailureCount());
        status.put("ingressQueueDepth", tradeEventProcessor.getIngressQueueDepth());
        status.put("ingressQueueCapacity", tradeEventProcessor.getIngressQueueCapacity());
        status.put("ingressPressureRatio", tradeEventProcessor.getIngressPressureRatio());
        status.put("ingressPressureMode", tradeEventProcessor.isIngressPressureMode());
        if (!status.containsKey("loadProfileApply")) status.put("loadProfileApply", loadProfileMetrics.snapshot().toMap());
        status.put("droppedEvents", tradeEventProcessor.getDroppedEventCount());
        status.put("throttledEvents", tradeEventProcessor.getThrottledEventCount());
        status.put("coalescedEvents", tradeEventProcessor.getCoalescedEventCount());
        status.put("eventsDrained", tradeEventProcessor.getProcessedEventCount());
        status.put("hotKeys", tradeEventProcessor.getIngressHotKeySnapshot());
        status.put("leadershipEnabled", leadershipEnabled && stringRedisTemplate != null);
        status.put("leadershipStatus", currentLeadershipStatus);
        status.put("leadershipReason", leadershipCoordinator.getLeadershipReason());
        status.put("collectorRuntimeActive", isRuntimeReady());
        status.put("isLeader", isRuntimeReady());
        status.put("collectorRole", leadershipEnabled
                ? (isRuntimeReady() ? "LEADER" : currentLeadershipStatus)
                : "STANDALONE");
        status.put("leadershipInstanceId", leadershipInstanceId);
        status.put("leadershipRunId", leadershipCoordinator.getLeadershipRunId());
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
        status.put("loadProfileObservationCurrent", observation == loadProfileObservation
                && java.util.Objects.equals(observation.get("collectorRuntimeGeneration"), runtimeGeneration)
                && java.util.Objects.equals(observation.get("collectorRuntimeActive"), isRuntimeReady()));
        return status;
    }

    // Getter for tests
    CollectorLeadershipCoordinator getLeadershipCoordinator() {
        return leadershipCoordinator;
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
                new URI(baseUrl), targetSymbols, tradeConsumerForCurrentRuntime());
        long generation = runtimeGeneration;
        // 注入 fast-reconnect 钩子：远端断开时立即重连，不再等待 monitor 2 分钟阈值
        client.setOnCloseHandler(() -> {
            if (bybitClient != client) {
                log.debug("Ignoring close callback from superseded Bybit client");
                return;
            }
            log.info("Bybit fast-reconnect triggered by remote close, symbols={}", targetSymbols.size());
            if (!collectorRuntimeActive.get() || shutdownRequested.get()) {
                log.info("Bybit fast-reconnect deferred until collector runtime is active");
                return;
            }
            if (!bybitReconnectDispatcher.submit(() -> reconnectBybitIfRuntimeActive(client, generation))) {
                log.debug("Bybit fast-reconnect already in progress");
            }
        });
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
            throw new IllegalStateException("Interrupted connecting Bybit", e);
        } catch (RuntimeException e) {
            closeBybitClientQuietly(client, existing);
            throw e;
        }
    }

    private synchronized void reconnectBybitIfRuntimeActive(BybitWebSocketClient closedClient, long generation) {
        if (!isRuntimeReady() || bybitClient != closedClient || runtimeGeneration != generation) {
            return;
        }
        try {
            connectToBybit(activeBybitSymbols, true);
        } catch (Exception ex) {
            log.warn("Bybit fast-reconnect failed, reason={}", ex.getClass().getSimpleName());
        }
    }

    // ── Utility (package‑private for tests) ───────────────────────────────────

    /**
     * 统一的交易所连接失败日志：连接性错误（不可达/握手失败）降 WARN 不打堆栈，
     * 真实代码错误保留 ERROR + 堆栈，便于排查同时不在 dev 无外网时刷屏。
     */
    private void logConnectFailure(String exchange, String group, Exception e) {
        if (WebSocketErrorClassifier.isConnectivityError(e)) {
            log.warn("{} group connect failed (connectivity) {}: {}", exchange, group, e.getMessage());
        } else {
            log.error("{} group connect failed {}: {}", exchange, group, e.getMessage(), e);
        }
    }

    static double computeMessagesPerSecond(long prevCount, long curCount, long prevMs, long curMs) {
        long dCount = curCount - prevCount;
        long dMs    = curMs    - prevMs;
        return (dCount <= 0 || dMs <= 0) ? 0.0d : (dCount * 1000.0d) / dMs;
    }

    private List<String> resolveSymbols(String exchange, List<String> fallback) {
        return CollectorSymbolPlanner.plannedSymbols(fallback, () -> symbolMappingClient.getSourceSymbols(exchange));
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
                new URI(okxApiProperties.getWsUrl()), groupSymbols, tradeConsumerForCurrentRuntime());
        try {
            client.connectBlocking();
            if (!WebSocketConnectionStability.remainsOpen(client)) {
                throw new IllegalStateException(
                        "Connection not stable post-handshake, state=" + client.getReadyState());
            }
            replaceSharedMappings(clientMap, groupSymbols, groupSymbols, client);
            log.info("OKX WebSocket connected for group: {}", groupSymbols);
        } catch (InterruptedException e) {
            // 与 Binance 分支对齐：中断时关闭悬挂 client 并抛出异常，
            // 避免 monitor 误判为"连接已恢复"而错过下一轮重连。
            Thread.currentThread().interrupt();
            log.error("Interrupted while connecting OKX group {}", groupSymbols);
            try {
                client.close();
            } catch (Exception closeErr) {
                log.debug("Closing dangling OKX client after interrupt failed: {}", closeErr.getMessage());
            }
            throw new IllegalStateException("Interrupted connecting OKX group " + groupSymbols, e);
        } catch (RuntimeException re) {
            // 连接稳定性校验失败等场景，同样关闭 client 防止线程/连接泄漏
            try {
                client.close();
            } catch (Exception closeErr) {
                log.debug("Closing dangling OKX client after error failed: {}", closeErr.getMessage());
            }
            throw re;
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
                    new URI(wsUrl), connectableSymbols, tradeConsumerForCurrentRuntime());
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
                // 握手期间中断的连接尚未进入注册表，必须在本分支关闭。
                try { client.close(); }
                catch (Exception closeError) { log.debug("Closing interrupted Binance client failed", closeError); }
                throw new IllegalStateException("Interrupted connecting Binance group " + connectableSymbols, ie);
            } catch (Exception e) {
                lastError = e;
                for (String symbol : connectableSymbols) {
                    binanceEndpointManager.markEndpointFailure(symbol, endpoint, e);
                }
                // 端点逐个回退失败是连接性事件，降 DEBUG；最终全部失败由调用方 catch 决定级别
                log.debug("Binance endpoint {} failed for group {}: {}", endpoint, connectableSymbols, e.getMessage());
                try { client.close(); } catch (Exception ignore) { /* ignore */ }
            }
        }
        connectableSymbols.forEach(binanceEndpointManager::scheduleReconnectBackoff);
        throw new IllegalStateException("Binance connect failed for group " + connectableSymbols + " on all endpoints", lastError);
    }

    private Consumer<TradeEvent> tradeConsumerForCurrentRuntime() {
        long generation = runtimeGeneration;
        return event -> tradeEventProcessor.process(event, generation);
    }

    private List<List<String>> buildOkxConnectionGroups(List<String> symbols) {
        return CollectorSymbolPlanner.partitionSymbols(
                normalizeOkxSymbols(symbols),
                Math.max(1, okxApiProperties.getSubscriptionBatchSize()));
    }

    private List<List<String>> buildBinanceConnectionGroups(List<String> symbols) {
        return CollectorSymbolPlanner.partitionSymbols(
                normalizeBinanceSymbols(symbols),
                Math.max(1, binanceProperties.getConnectionBatchSize()));
    }

    private List<String> resolveOkxGroupSymbols(String symbol) {
        String normalized = normalizeOkxSymbol(symbol);
        if (!activeOkxSymbols.contains(normalized)) return List.of();
        return CollectorSymbolPlanner.resolveReconnectGroup(
                normalized,
                activeOkxSymbols,
                Math.max(1, okxApiProperties.getSubscriptionBatchSize()));
    }

    private List<String> resolveBinanceGroupSymbols(String symbol) {
        String normalized = binanceEndpointManager.normalizeBinanceSubscriptionSymbol(symbol);
        if (!activeBinanceSymbols.contains(normalized)) return List.of();
        return CollectorSymbolPlanner.resolveReconnectGroup(
                normalized,
                activeBinanceSymbols,
                Math.max(1, binanceProperties.getConnectionBatchSize()));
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
        return SymbolUtils.normalizeSymbol(symbol.trim());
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
            try {
                client.close();
            } catch (Exception failure) {
                log.debug("Best-effort replaced client close failed: type={}",
                        failure.getClass().getSimpleName());
            }
        });
    }

    private int uniqueOpenClientCount(
            java.util.Collection<? extends org.java_websocket.client.WebSocketClient> clients) {
        return (int) clients.stream()
                .filter(java.util.Objects::nonNull)
                .filter(org.java_websocket.client.WebSocketClient::isOpen)
                .distinct()
                .count();
    }

    private void initKafkaMonitorStats() {
        try {
            long now = System.currentTimeMillis();
            stringRedisTemplate.opsForValue().set(RedisKeys.KAFKA_MESSAGES_RECEIVED, "0");
            stringRedisTemplate.opsForValue().set(RedisKeys.KAFKA_MESSAGES_PER_SECOND, "0.0");
            stringRedisTemplate.opsForValue().set(RedisKeys.KAFKA_LAST_MESSAGE_TIME, String.valueOf(now));
            stringRedisTemplate.opsForValue().set(RedisKeys.KAFKA_STATUS, "STARTING");
            stringRedisTemplate.opsForValue().set(
                    RedisKeys.buildKafkaTopicMetricKey(KafkaTopics.CRYPTO_TRADES, "messages_received"), "0");
            stringRedisTemplate.opsForValue().set(
                    RedisKeys.buildKafkaTopicMetricKey(KafkaTopics.CRYPTO_TRADES, "messages_per_second"), "0.0");
            stringRedisTemplate.opsForValue().set(
                    RedisKeys.buildKafkaTopicMetricKey(KafkaTopics.CRYPTO_TRADES, "last_message_time"),
                    String.valueOf(now));
            stringRedisTemplate.opsForValue().set(
                    RedisKeys.buildKafkaTopicMetricKey(KafkaTopics.CRYPTO_TRADES, "last_update_time"),
                    String.valueOf(now));
            stringRedisTemplate.opsForValue().set(
                    RedisKeys.buildKafkaTopicMetricKey(KafkaTopics.CRYPTO_TRADES, "status"), "STARTING");
            stringRedisTemplate.opsForValue().set(
                    RedisKeys.buildKafkaTopicMetricKey(KafkaTopics.CRYPTO_TRADES, "producer"), "CollectorService");
        } catch (Exception e) {
            log.warn("Failed to init Kafka monitor stats: {}", e.getMessage());
        }
    }

    private synchronized void reconcileLoadSheddingState() {
        DqRemediationCommand remediationPlan = loadDqRemediationPlan();
        currentDqRemediation = remediationPlan;
        CollectorLoadSheddingPolicy.LoadProfilePlan plan = planLoadProfile(remediationPlan, System.currentTimeMillis());
        applyLoadProfile(
                plan.okxSymbols(),
                plan.binanceSymbols(),
                plan.bybitSymbols(),
                plan.loadSheddingActive(),
                plan.ingressLoadSheddingActive(),
                plan.reason());
    }

    private CollectorLoadSheddingPolicy.LoadProfilePlan planLoadProfile(DqRemediationCommand remediationPlan, long now) {
        CollectorLoadSheddingPolicy.LoadSheddingDecision decision = CollectorLoadSheddingPolicy.evaluateTransition(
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

        return CollectorLoadSheddingPolicy.planLoadProfile(
                configuredOkxSymbols,
                configuredBinanceSymbols,
                configuredBybitSymbols,
                remediationPlan,
                decision,
                ingressLoadSheddingActive.get(),
                normalizeStdSymbols(loadSheddingCoreSymbols),
                normalizeBinanceSymbols(loadSheddingCoreSymbols),
                normalizeStdSymbols(loadSheddingCoreSymbols),
                binanceEndpointManager::resolveStdSymbol);
    }

    private void publishLoadProfileObservation() {
        loadProfileObservation = Map.of("dqRemediation", Map.copyOf(currentDqRemediation.toMap()),
                "activeOkxSymbols", List.copyOf(activeOkxSymbols), "activeBinanceSymbols", List.copyOf(activeBinanceSymbols),
                "activeBybitSymbols", List.copyOf(activeBybitSymbols), "loadSheddingActive", loadSheddingActive.get(),
                "ingressLoadSheddingActive", ingressLoadSheddingActive.get(), "loadProfileApply", loadProfileMetrics.snapshot().toMap(),
                "collectorRuntimeGeneration", runtimeGeneration, "collectorRuntimeActive", isRuntimeReady());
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
        CollectorLoadProfileState previousState = new CollectorLoadProfileState(
                activeOkxSymbols,
                activeBinanceSymbols,
                activeBybitSymbols,
                loadSheddingActive.get(),
                ingressLoadSheddingActive.get());
        CollectorLoadProfileState targetState = new CollectorLoadProfileState(
                normalizedOkx,
                normalizedBinance,
                normalizedBybit,
                activateLoadShedding,
                activateIngressLoadShedding);
        boolean forceApply = !loadProfileMetrics.snapshot().runtimeConsistent();
        if (targetState.differsFrom(previousState) || forceApply) {
            loadProfileMetrics.beginApplication();
            publishLoadProfileObservation();
            log.warn("Collector load profile switching: reason={}, loadSheddingActive={}, okx {} -> {}, binance {} -> {}, bybit {} -> {}",
                    reason,
                    activateLoadShedding,
                    previousState.okxSymbols(),
                    targetState.okxSymbols(),
                    previousState.binanceSymbols(),
                    targetState.binanceSymbols(),
                    previousState.bybitSymbols(),
                    targetState.bybitSymbols());
        }

        CollectorLoadProfileApplier.ApplyResult result = CollectorLoadProfileApplier.apply(
                previousState,
                targetState,
                forceApply,
                profile -> switchSubscriptions(profile.okxSymbols(), profile.binanceSymbols(), profile.bybitSymbols()),
                this::commitLoadProfile);
        loadProfileMetrics.record(result);
        publishLoadProfileObservation();
        logLoadProfileApplyResult(reason, previousState, result);
    }

    private void switchSubscriptions(
            List<String> okxSymbols,
            List<String> binanceSymbols,
            List<String> bybitSymbols) throws URISyntaxException {
        subscriptionSwitcher.rebuildOkx(okxSymbols);
        subscriptionSwitcher.rebuildBinance(binanceSymbols);
        subscriptionSwitcher.rebuildBybit(bybitSymbols);
    }

    private void commitLoadProfile(CollectorLoadProfileState profile) {
        sourceHealthService.refreshExpectedSourceCoverageBaseline(
                profile.okxSymbols(),
                profile.binanceSymbols(),
                profile.bybitSymbols());
        activeOkxSymbols = profile.okxSymbols();
        activeBinanceSymbols = profile.binanceSymbols();
        activeBybitSymbols = profile.bybitSymbols();
        loadSheddingActive.set(profile.loadSheddingActive());
        ingressLoadSheddingActive.set(profile.ingressLoadSheddingActive());
        refreshTrackedSymbols();
    }

    private void logLoadProfileApplyResult(
            String reason,
            CollectorLoadProfileState previousState,
            CollectorLoadProfileApplier.ApplyResult result) {
        if (result.originalError() == null) {
            return;
        }
        log.error("Collector load profile apply failed: reason={}, stage={}, err={}",
                reason,
                result.originalFailureStage(),
                result.originalError().getMessage(),
                result.originalError());
        if (result.rollbackSucceeded()) {
            log.warn("Collector load profile rollback succeeded: reason={}, loadSheddingActive={}",
                    reason, previousState.loadSheddingActive());
            return;
        }
        if (result.rollbackError() != null) {
            log.error(
                    "Collector load profile rollback failed after apply error: reason={}, originalStage={}, rollbackStage={}, originalErr={}, rollbackErr={}",
                    reason,
                    result.originalFailureStage(),
                    result.rollbackFailureStage(),
                    result.originalError().getMessage(),
                    result.rollbackError().getMessage(),
                    result.rollbackError());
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
            BybitWebSocketClient previous = bybitClient;
            bybitClient = null;
            closeBybitClientQuietly(previous, null);
            return;
        }
        connectToBybit(targetSymbols, true);
    }

    private void closeAllOkxClients() {
        new LinkedHashSet<>(clientMap.values()).forEach(c -> closeClientBestEffort(c, "OKX"));
        clientMap.clear();
    }

    private void closeAllBinanceClients() {
        new LinkedHashSet<>(binanceClientMap.values()).forEach(c -> closeClientBestEffort(c, "Binance"));
        binanceClientMap.clear();
    }

    private void closeBybitClientQuietly(BybitWebSocketClient clientToClose, BybitWebSocketClient retainedClient) {
        if (clientToClose == null || clientToClose == retainedClient) {
            return;
        }
        closeClientBestEffort(clientToClose, "Bybit");
    }

    private void closeClientBestEffort(
            org.java_websocket.client.WebSocketClient client,
            String source) {
        try {
            client.close();
        } catch (Exception failure) {
            log.debug("Best-effort {} client close failed: type={}",
                    source, failure.getClass().getSimpleName());
        }
    }

    private List<String> normalizeStdSymbols(List<String> symbols) {
        return normalizeSymbols(symbols, BinanceEndpointManager::normalizeToStdSymbol);
    }

    private void refreshTrackedSymbols() {
        trackedSymbols.clear();
        trackedSymbols.addAll(CollectorSymbolPlanner.buildTrackedSymbolsSnapshot(
                activeOkxSymbols,
                activeBybitSymbols,
                activeBinanceSymbols,
                binanceEndpointManager::resolveStdSymbol));
    }

    private DqRemediationCommand loadDqRemediationPlan() {
        if (!externalRemediationEnabled) {
            return DqRemediationCommand.inactive("disabled", DqRemediationCommand.ReadStatus.DISABLED);
        }
        try {
            String json = loadDqRemediationPayload();
            if (json == null) {
                return DqRemediationCommand.inactive("missing-plan", DqRemediationCommand.ReadStatus.CURRENT);
            }
            long now = System.currentTimeMillis();
            return DqRemediationCommand.fromJson(json, now);
        } catch (Exception ex) {
            loadProfileMetrics.recordRemediationReadFailure();
            log.warn("Failed to load DQ remediation plan: errorType={}", ex.getClass().getSimpleName());
            return currentDqRemediation.afterReadFailure(System.currentTimeMillis());
        }
    }

    private String loadDqRemediationPayload() {
        if (stringRedisTemplate == null) throw new IllegalStateException("DQ control store is unavailable");
        return stringRedisTemplate.opsForValue().get(DQ_REMEDIATION_KEY);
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

}
