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
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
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
 * <h3>重构说明（A3 & L-C3 二次拆分）</h3>
 * Flink 流状态与分布式锁拆分重构：
 * 分布式锁主备协调逻辑被提取至 {@link CollectorLeadershipCoordinator}，
 * 本类只保留 WebSocket 行情物理连接生命周期管理和状态同步镜像，遵循 SRP 原则。
 *
 * @author Qingyang Han
 * @since 2.2.0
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
    private final RedisTemplate<String, Object> redisTemplate;
    private final StringRedisTemplate stringRedisTemplate;

    /**
     * [P0-2] 旁路盘口深度采集（独立于 trade 链路，可经 crypto.collector.depth.enabled 开关）。
     * 用 setter 可选注入，避免改动本类多个构造函数重载；仅用于注入 leadership fencing。
     */
    private DepthCollectorService depthCollectorService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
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
    private final AtomicLong pressureModeSinceMs = new AtomicLong(0L);
    private final AtomicLong recoveryModeSinceMs = new AtomicLong(0L);
    private final AtomicLong leadershipLastRenewAtMs = new AtomicLong(0L);
    private final AtomicLong leadershipLastTransitionAtMs = new AtomicLong(0L);
    private final AtomicReference<String> leadershipStatus = new AtomicReference<>("STARTING");
    private final AtomicReference<String> leadershipReason = new AtomicReference<>("booting");
    private final AtomicReference<String> observedLeaderInstanceId = new AtomicReference<>("");
    private final AtomicReference<String> observedLeaderRunId = new AtomicReference<>("");
    private volatile DqRemediationCommand currentDqRemediation = DqRemediationCommand.inactive("not-loaded");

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
        this.leadershipCoordinator = new CollectorLeadershipCoordinator(stringRedisTemplate);

        // 核心：在构造函数中立即注册监听器！
        // 保证即使在单元测试中不调用 init()，协调器的状态机回调也能安全通知并同步状态至 service。
        this.leadershipCoordinator.registerListener(new LeadershipListener() {
            @Override
            public void onLeadershipAcquired(String reason) {
                startCollectorRuntime(reason);
            }

            @Override
            public void onLeadershipLost(String reason) {
                stopCollectorRuntime(reason);
            }

            @Override
            public void onLeadershipHeartbeat() {
                selfHealRuntimeIfNeeded();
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
                leadershipActive.set(active);
                leadershipStatus.set(status);
                leadershipReason.set(reason);
                observedLeaderInstanceId.set(observedLeaderInstanceIdVal);
                observedLeaderRunId.set(observedLeaderRunIdVal);
                leadershipLastRenewAtMs.set(lastRenewAtMs);
                leadershipLastTransitionAtMs.set(lastTransitionAtMs);
            }
        });
    }

    /**
     * [自愈] 持有 Leader 期间每个续约心跳调用：若运行时因首次启动失败/异常未激活，
     * 幂等地重新拉起（startCollectorRuntime 内部已有 active 守卫），
     * 根除「是 Leader 却不采集」的假健康永久卡死。
     */
    private void selfHealRuntimeIfNeeded() {
        if (!collectorRuntimeActive.get()) {
            log.warn("Leader but collector runtime inactive — self-healing via runtime restart");
            try {
                startCollectorRuntime("heartbeat-self-heal");
            } catch (RuntimeException ex) {
                log.warn("Self-heal runtime start failed (will retry next heartbeat): {}", ex.getMessage());
            }
        }
    }

    @Autowired(required = false)
    public void setLeadershipCoordinator(CollectorLeadershipCoordinator leadershipCoordinator) {
        if (leadershipCoordinator != null) {
            // 如果 Spring 容器注入了新的 Coordinator 实例，我们需要将原本的 listener 重新注册给它。
            this.leadershipCoordinator = leadershipCoordinator;
            this.leadershipCoordinator.registerListener(new LeadershipListener() {
                @Override
                public void onLeadershipAcquired(String reason) {
                    startCollectorRuntime(reason);
                }

                @Override
                public void onLeadershipLost(String reason) {
                    stopCollectorRuntime(reason);
                }

                @Override
                public void onLeadershipHeartbeat() {
                    selfHealRuntimeIfNeeded();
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
                    leadershipActive.set(active);
                    leadershipStatus.set(status);
                    leadershipReason.set(reason);
                    observedLeaderInstanceId.set(observedLeaderInstanceIdVal);
                    observedLeaderRunId.set(observedLeaderRunIdVal);
                    leadershipLastRenewAtMs.set(lastRenewAtMs);
                    leadershipLastTransitionAtMs.set(lastTransitionAtMs);
                }
            });
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    /**
     * 服务初始化：建立全部交易所 WebSocket 连接，然后启动 CollectorMonitorDaemon。
     */
    @PostConstruct
    public void init() {
        log.info("Initializing Data Collector Service...");
        // [H-C3] 向 TradeEventProcessor 注入 fencing supplier；
        // 旧 leader 在 GC 唤醒后 leadershipActive=false，Kafka 写入路径将自动短路。
        tradeEventProcessor.setLeadershipGate(
                () -> leadershipActive.get() && collectorRuntimeActive.get(),
                () -> leadershipCoordinator.getLeadershipRunId());
        // [P0-2] depth 旁路与 trade 链路共享同一 leadership fencing，避免双写
        if (depthCollectorService != null) {
            depthCollectorService.setLeadershipGate(
                    () -> leadershipActive.get() && collectorRuntimeActive.get());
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
        leadershipCoordinator.stop("shutdown");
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

        // [B2] 组连接失败在 dev 无外网时每轮发生，连接性错误降 WARN（不打堆栈），真实错误 ERROR。
        for (List<String> group : okxGroups) {
            try { connectToOkxGroup(group); }
            catch (Exception e) { logConnectFailure("OKX", group.toString(), e); }
        }
        if (binanceProperties.isEnabled()) {
            for (List<String> group : binanceGroups) {
                try { connectToBinanceGroup(group); }
                catch (Exception e) { logConnectFailure("Binance", group.toString(), e); }
            }
        }
        if (bybitProperties.isEnabled() && !activeBybitSymbols.isEmpty()) {
            try { connectToBybit(activeBybitSymbols); }
            catch (Exception e) { logConnectFailure("Bybit", activeBybitSymbols.toString(), e); }
        }

        sourceHealthService.refreshExpectedSourceCoverageBaseline(activeOkxSymbols, activeBinanceSymbols, activeBybitSymbols);
        log.info("Collector runtime ready — okxConnections={}, okxSymbols={}, binanceConnections={}, binanceSymbols={}, bybit={}",
                uniqueClientCount(clientMap.values()),
                clientMap.size(),
                uniqueClientCount(binanceClientMap.values()),
                binanceClientMap.size(),
                bybitClient != null && bybitClient.isOpen());

        initKafkaMonitorStats();

        // [自愈安全] 若上次启动半途失败留下 daemon，先停掉避免重试时泄漏第二个 daemon
        CollectorMonitorDaemon previousDaemon = monitorDaemon;
        if (previousDaemon != null) {
            previousDaemon.stop();
            monitorDaemon = null;
        }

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
        currentDqRemediation = DqRemediationCommand.inactive(reason == null ? "runtime-stopped" : reason);
        collectorRuntimeActive.set(false);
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
                new URI(baseUrl), targetSymbols, tradeEventProcessor::process);
        // [H-C7] 注入 fast-reconnect 钩子：远端断开时立即重连，不再等待 monitor 2 分钟阈值
        client.setOnCloseHandler(() -> {
            log.info("Bybit fast-reconnect triggered by remote close, symbols={}", targetSymbols.size());
            try {
                connectToBybit(targetSymbols, true);
            } catch (Exception ex) {
                log.warn("Bybit fast-reconnect failed: {}", ex.getMessage());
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

    // ── Utility (package‑private for tests) ───────────────────────────────────

    /**
     * [B2] 统一的交易所连接失败日志：连接性错误（不可达/握手失败）降 WARN 不打堆栈，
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
            // [C-06 修复] 与 Binance 分支对齐：中断时关闭悬挂 client 并抛出异常，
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
                // [B2] 端点逐个回退失败是连接性事件，降 DEBUG；最终全部失败由调用方 catch 决定级别
                log.debug("Binance endpoint {} failed for group {}: {}", endpoint, connectableSymbols, e.getMessage());
                try { client.close(); } catch (Exception ignore) { /* ignore */ }
            }
        }
        connectableSymbols.forEach(binanceEndpointManager::scheduleReconnectBackoff);
        throw new IllegalStateException("Binance connect failed for group " + connectableSymbols + " on all endpoints", lastError);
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
        return CollectorSymbolPlanner.resolveReconnectGroup(
                normalizeOkxSymbol(symbol),
                activeOkxSymbols == null || activeOkxSymbols.isEmpty() ? configuredOkxSymbols : activeOkxSymbols,
                Math.max(1, okxApiProperties.getSubscriptionBatchSize()));
    }

    private List<String> resolveBinanceGroupSymbols(String symbol) {
        return CollectorSymbolPlanner.resolveReconnectGroup(
                binanceEndpointManager.normalizeBinanceSubscriptionSymbol(symbol),
                activeBinanceSymbols == null || activeBinanceSymbols.isEmpty() ? configuredBinanceSymbols : activeBinanceSymbols,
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
        DqRemediationCommand remediationPlan = loadDqRemediationPlan();
        currentDqRemediation = remediationPlan;
        long now = System.currentTimeMillis();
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

        boolean nextIngressLoadSheddingActive = ingressLoadSheddingActive.get();
        if (decision.action() == CollectorLoadSheddingPolicy.LoadSheddingAction.ACTIVATE_REDUCED) {
            nextIngressLoadSheddingActive = true;
        } else if (decision.action() == CollectorLoadSheddingPolicy.LoadSheddingAction.RESTORE_FULL) {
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
            nextOkxSymbols = CollectorLoadSheddingPolicy.selectSymbols(nextOkxSymbols, normalizeStdSymbols(loadSheddingCoreSymbols));
            nextBinanceSymbols = CollectorLoadSheddingPolicy.selectSymbols(nextBinanceSymbols, normalizeBinanceSymbols(loadSheddingCoreSymbols));
            nextBybitSymbols = CollectorLoadSheddingPolicy.selectSymbols(nextBybitSymbols, normalizeStdSymbols(loadSheddingCoreSymbols));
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
        trackedSymbols.addAll(CollectorSymbolPlanner.buildTrackedSymbolsSnapshot(
                activeOkxSymbols,
                activeBybitSymbols,
                activeBinanceSymbols,
                binanceEndpointManager::resolveStdSymbol));
    }

    private DqRemediationCommand loadDqRemediationPlan() {
        if (!externalRemediationEnabled) {
            return DqRemediationCommand.inactive("disabled");
        }
        try {
            Map<String, Object> payload = toMap(loadDqRemediationPayload());
            if (payload.isEmpty()) {
                return DqRemediationCommand.inactive("missing-plan");
            }
            long now = System.currentTimeMillis();
            return DqRemediationCommand.fromPayload(payload, now);
        } catch (Exception ex) {
            log.warn("Failed to load DQ remediation plan: {}", ex.getMessage());
            return DqRemediationCommand.inactive("read-error");
        }
    }

    private Object loadDqRemediationPayload() {
        if (stringRedisTemplate != null) {
            String raw = stringRedisTemplate.opsForValue().get(DQ_REMEDIATION_KEY);
            if (raw != null && !raw.isBlank()) {
                return raw;
            }
        }
        return redisTemplate.opsForValue().get(DQ_REMEDIATION_KEY);
    }

    private List<String> applySuppressedSymbols(
            List<String> configuredSymbols,
            DqRemediationCommand remediationPlan,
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
            CollectorLoadSheddingPolicy.LoadSheddingDecision decision,
            DqRemediationCommand remediationPlan,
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

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private Map<String, Object> toMap(Object value) {
        if (value instanceof String rawJson && !rawJson.isBlank()) {
            return JsonUtil.fromJsonToMap(rawJson);
        }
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

    private record LoadProfileState(
            List<String> okxSymbols,
            List<String> binanceSymbols,
            List<String> bybitSymbols,
            boolean loadSheddingActive,
            boolean ingressLoadSheddingActive) {
    }

}
