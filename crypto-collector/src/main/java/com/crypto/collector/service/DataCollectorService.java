package com.crypto.collector.service;

import com.crypto.collector.client.BinanceWebSocketClient;
import com.crypto.collector.client.BybitWebSocketClient;
import com.crypto.collector.client.OkxWebSocketClient;
import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 数据采集服务
 * <p>
 * 系统的数据入口。负责管理 WebSocket 连接生命周期，并将实时交易流转发至 Kafka。
 * 包含连接状态监控、流量统计及自动重连守护进程。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class DataCollectorService {
    private static final String DEFAULT_BINANCE_WS_BASE_URL = "wss://stream.binance.com:9443";
    private static final BigDecimal COVERAGE_EPSILON = new BigDecimal("0.0001");

    private final OkxApiProperties okxApiProperties;
    private final BinanceProperties binanceProperties;
    private final BybitProperties bybitProperties;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final RedisTemplate<String, Object> redisTemplate;
    private final LakehouseArchiveService lakehouseArchiveService;
    private final LakehouseParquetArchiveService lakehouseParquetArchiveService;
    private final SymbolMappingClient symbolMappingClient;

    private static final Map<String, BigDecimal> SOURCE_BASE_WEIGHTS = Map.of(
            "okx", new BigDecimal("1.00"),
            "binance", new BigDecimal("1.05"),
            "bybit", new BigDecimal("0.95"));

    @Value("${collector.source-health.min-healthy-coverage:0.666}")
    private BigDecimal minHealthyCoverage;

    @Value("${collector.source-health.health-stale-ms:180000}")
    private long sourceHealthStaleMs;

    @Value("${collector.source-health.reconnect-stale-ms:120000}")
    private long sourceReconnectStaleMs;

    @Value("${collector.source-health.redis-error-log-interval-ms:30000}")
    private long redisErrorLogIntervalMs;

    /**
     * WebSocket客户端映射
     * <p>
     * Key: 交易对符号（如BTC-USDT），Value: WebSocket客户端实例
     */
    private final Map<String, OkxWebSocketClient> clientMap = new ConcurrentHashMap<>();

    /**
     * Binance 客户端映射
     */
    private final Map<String, BinanceWebSocketClient> binanceClientMap = new ConcurrentHashMap<>();
    private final Map<String, String> binancePreferredEndpointBySymbol = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Long>> binanceEndpointPenaltyUntilBySymbol = new ConcurrentHashMap<>();
    private final Map<String, Long> binanceEndpointPenaltyUntilGlobal = new ConcurrentHashMap<>();
    private final Map<String, Integer> binanceReconnectFailuresBySymbol = new ConcurrentHashMap<>();
    private final Map<String, Long> binanceNextRetryAtBySymbol = new ConcurrentHashMap<>();
    private final Map<String, Integer> binanceStaleCyclesBySymbol = new ConcurrentHashMap<>();
    private final Map<String, Long> binanceSourceSuppressedUntilByStdSymbol = new ConcurrentHashMap<>();

    /**
     * Bybit 客户端（单连接多订阅）
     */
    private volatile BybitWebSocketClient bybitClient;

    /**
     * 消息计数器
     * <p>
     * 统计已发送到Kafka的消息总数，使用原子操作保证线程安全
     */
    private final AtomicLong messageCount = new AtomicLong(0);
    private final AtomicLong redisFailureCounter = new AtomicLong(0);
    private final AtomicLong lastRedisFailureLogTs = new AtomicLong(0);
    private final AtomicBoolean redisUnavailable = new AtomicBoolean(false);
    private final Set<String> trackedSymbols = ConcurrentHashMap.newKeySet();
    private final Map<String, SymbolSourceHealth> symbolHealthCache = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> expectedStdSymbolsBySource = new ConcurrentHashMap<>();

    /**
     * 上次统计更新时间
     * <p>
     * 用于计算消息速率，避免频繁更新Redis
     */
    private final AtomicLong lastStatsUpdateTime = new AtomicLong(System.currentTimeMillis());
    private final AtomicLong lastStatsMessageCount = new AtomicLong(0);

    public DataCollectorService(OkxApiProperties okxApiProperties,
            BinanceProperties binanceProperties,
            BybitProperties bybitProperties,
            KafkaTemplate<String, String> kafkaTemplate,
            RedisTemplate<String, Object> redisTemplate,
            LakehouseArchiveService lakehouseArchiveService,
            LakehouseParquetArchiveService lakehouseParquetArchiveService,
            SymbolMappingClient symbolMappingClient) {
        this.okxApiProperties = okxApiProperties;
        this.binanceProperties = binanceProperties;
        this.bybitProperties = bybitProperties;
        this.kafkaTemplate = kafkaTemplate;
        this.redisTemplate = redisTemplate;
        this.lakehouseArchiveService = lakehouseArchiveService;
        this.lakehouseParquetArchiveService = lakehouseParquetArchiveService;
        this.symbolMappingClient = symbolMappingClient;
    }

    /**
     * 服务初始化
     * <p>
     * 1. 读取待采集的 Symbol 列表。<br>
     * 2. 建立 WebSocket 连接池。<br>
     * 3. 初始化 Redis 监控指标。<br>
     * 4. 启动连接守护线程 {@code OKX-WebSocket-Monitor}。
     * </p>
     */
    @PostConstruct
    public void init() {
        log.info("Initializing Data Collector Service...");
        symbolMappingClient.refreshMappings();
        List<String> symbols = resolveSymbols("okx", okxApiProperties.getSymbols());
        log.info("OKX symbols to collect: {}", symbols);
        if (symbols != null) {
            //  为每个交易对创建 WebSocket 连接
            for (String symbol : symbols) {
                try {
                    connectToSymbol(symbol.trim());
                } catch (Exception e) {
                    log.error("Failed to connect to {}: {}", symbol, e.getMessage(), e);
                }
            }
        }

        List<String> binanceSymbols = resolveSymbols("binance", binanceProperties.getSymbols());
        if (binanceProperties.isEnabled() && binanceSymbols != null) {
            for (String symbol : binanceSymbols) {
                try {
                    connectToBinanceSymbol(symbol.trim());
                } catch (Exception e) {
                    log.error("Failed to connect Binance {}: {}", symbol, e.getMessage(), e);
                }
            }
        }

        List<String> bybitSymbols = resolveSymbols("bybit", bybitProperties.getSymbols());
        if (bybitProperties.isEnabled() && bybitSymbols != null
                && !bybitSymbols.isEmpty()) {
            try {
                connectToBybit(bybitSymbols);
            } catch (Exception e) {
                log.error("Failed to connect Bybit: {}", e.getMessage(), e);
            }
        }
        refreshExpectedSourceCoverageBaseline(symbols, binanceSymbols, bybitSymbols);

        log.info("Data Collector initialized. okx={}, binance={}, bybit={}",
                clientMap.size(), binanceClientMap.size(), bybitClient != null && bybitClient.isOpen());

        // 初始化Kafka监控统计
        try {
            long now = System.currentTimeMillis();
            redisTemplate.opsForValue().set("monitor:kafka:messages_received", 0L);
            redisTemplate.opsForValue().set("monitor:kafka:messages_per_second", 0.0);
            redisTemplate.opsForValue().set("monitor:kafka:last_message_time", now);
            redisTemplate.opsForValue().set("monitor:kafka:status", "STARTING");
            lastStatsUpdateTime.set(now);
            lastStatsMessageCount.set(0L);
            log.info("Kafka monitoring stats initialized in Redis");
        } catch (Exception e) {
            log.warn("Failed to initialize Kafka monitoring stats: {}", e.getMessage());
        }

        // 启动监控线程
        startMonitoringThread();
    }

    /**
     * 连接到指定交易对
     */
    private synchronized void connectToSymbol(String symbol) throws URISyntaxException {
        // 如果已存在且连接正常，则跳过
        OkxWebSocketClient existingClient = clientMap.get(symbol);
        if (existingClient != null && existingClient.isOpen()) {
            return;
        }

        // 如果存在但已关闭，先清理
        if (existingClient != null) {
            try {
                existingClient.close();
            } catch (Exception e) {
                /* ignore */ }
            clientMap.remove(symbol);
        }

        // OKX WebSocket URL: wss://ws.okx.com:8443/ws/v5/public
        String wsUrl = okxApiProperties.getWsUrl();
        URI uri = new URI(wsUrl);

        log.info("Connecting to OKX: {} for symbol: {}", wsUrl, symbol);

        OkxWebSocketClient client = new OkxWebSocketClient(
                uri,
                symbol,
                this::handleTradeEvent);

        try {
            client.connectBlocking(); // 使用阻塞连接以确保立即知道状态
            clientMap.put(symbol, client);
            log.info("OKX WebSocket client connected for: {}", symbol);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while connecting to {}", symbol);
        } catch (Exception e) {
            log.error("Failed to connect to {}: {}", symbol, e.getMessage());
            throw e; // 抛出异常让调用者知道失败
        }
    }

    private synchronized void connectToBinanceSymbol(String symbol) throws URISyntaxException {
        String key = normalizeBinanceSubscriptionSymbol(symbol);
        if (key.isBlank()) {
            return;
        }
        if (isBinanceReconnectBackoffActive(key)) {
            long remainMs = remainingBinanceReconnectBackoffMs(key);
            if (log.isDebugEnabled()) {
                log.debug("Skip Binance connect for {} due to backoff, remainingMs={}", key, remainMs);
            }
            return;
        }

        BinanceWebSocketClient existingClient = binanceClientMap.get(key);
        if (existingClient != null && existingClient.isOpen()) {
            return;
        }
        if (existingClient != null) {
            try {
                existingClient.close();
            } catch (Exception e) {
                /* ignore */ }
            binanceClientMap.remove(key);
        }

        Exception lastError = null;
        List<String> endpoints = buildBinanceEndpointCandidatesForSymbol(key);
        for (String endpoint : endpoints) {
            if (!isBinanceEndpointAllowedForSymbol(key, endpoint)) {
                continue;
            }
            String wsUrl = buildBinanceWsUrl(endpoint, key);
            URI uri = new URI(wsUrl);
            BinanceWebSocketClient client = new BinanceWebSocketClient(uri, key, this::handleTradeEvent);
            try {
                log.info("Connecting to Binance endpoint: {} for symbol: {}", wsUrl, key);
                client.connectBlocking();
                if (!client.isOpen()) {
                    throw new IllegalStateException(
                            "WebSocket closed immediately after handshake, state=" + client.getReadyState());
                }
                binanceClientMap.put(key, client);
                markBinanceEndpointSuccess(key, endpoint);
                log.info("Binance WebSocket client connected for: {} via {}", key, endpoint);
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while connecting Binance " + key, e);
            } catch (Exception e) {
                lastError = e;
                markBinanceEndpointFailure(key, endpoint, e);
                log.warn("Failed Binance endpoint {} for {}: {}", endpoint, key, e.getMessage());
                try {
                    client.close();
                } catch (Exception ignore) {
                    // ignore
                }
            }
        }

        scheduleBinanceReconnectBackoff(key);
        String message = "Failed to connect Binance for symbol " + key + " on all configured endpoints";
        log.error(message);
        throw new IllegalStateException(message, lastError);
    }

    private synchronized void connectToBybit(List<String> symbols) throws URISyntaxException {
        if (bybitClient != null && bybitClient.isOpen()) {
            return;
        }
        if (bybitClient != null) {
            try {
                bybitClient.close();
            } catch (Exception e) {
                /* ignore */ }
            bybitClient = null;
        }

        String baseUrl = bybitProperties.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "wss://stream.bybit.com/v5/public/spot";
        }
        URI uri = new URI(baseUrl);
        bybitClient = new BybitWebSocketClient(uri, symbols, this::handleTradeEvent);
        try {
            bybitClient.connectBlocking();
            log.info("Bybit WebSocket connected with {} symbols", symbols.size());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while connecting Bybit");
        } catch (Exception e) {
            log.error("Failed to connect Bybit: {}", e.getMessage());
            throw e;
        }
    }

    /**
     * 处理交易事件回调
     * <p>
     * 核心转发逻辑：TradeEvent &rarr; JSON &rarr; Kafka (Key=Symbol)。
     * 异步发送以保证高吞吐，并定期更新 Redis 吞吐量统计。
     * </p>
     * 
     * @param tradeEvent 原始交易事件
     */
    private void handleTradeEvent(TradeEvent tradeEvent) {
        try {
            if (tradeEvent == null) {
                return;
            }
            if (tradeEvent.getEventType() == null || tradeEvent.getEventType().isBlank()) {
                tradeEvent.setEventType("trade");
            }
            // 序列化为 JSON
            String json = JsonUtil.toJson(tradeEvent);
            if (json == null || json.isEmpty()) {
                log.warn("Failed to serialize trade event: {}", tradeEvent);
                return;
            }

            String source = normalizeSource(tradeEvent.getSourceExchange());
            tradeEvent.setSourceExchange(source);
            String sourceSymbol = tradeEvent.getSourceSymbol();
            String stdSymbol = symbolMappingClient.mapStdSymbol(source, sourceSymbol);
            if (stdSymbol == null || stdSymbol.isBlank()) {
                stdSymbol = symbolMappingClient.mapStdSymbol(source, tradeEvent.getSymbol());
            }
            if (stdSymbol != null && !stdSymbol.isBlank()) {
                tradeEvent.setSymbol(stdSymbol);
            }
            if ("binance".equals(source)) {
                markBinanceSymbolFresh(sourceSymbol, tradeEvent.getSymbol());
            }
            // 获取交易对符号作为 Kafka 的 key
            String symbol = tradeEvent.getSymbol();
            if (symbol == null || symbol.isEmpty()) {
                log.warn("Trade event has null symbol: {}", tradeEvent);
                return;
            }
            if (tradeEvent.getDqScore() == null) {
                tradeEvent.setDqScore(computeDqScore(tradeEvent));
            }
            trackedSymbols.add(symbol);

            int availableSources = 0;
            try {
                updateSourceMarketState(symbol, source, tradeEvent);
                availableSources = updateFusedMarketState(symbol);
                updateLatencyMetrics(tradeEvent);
                updateDqMetrics(symbol, tradeEvent, availableSources);
                markRedisOperationSuccess();
            } catch (Exception e) {
                logRedisOperationFailure("realtime-state-update", source, symbol, e);
            }

            lakehouseArchiveService.append(tradeEvent, json);
            lakehouseParquetArchiveService.append(tradeEvent);

            // 异步发送到 Kafka
            var future = kafkaTemplate.send(KafkaTopics.CRYPTO_TRADES, symbol, json);
            future.whenComplete((result, ex) -> {
                if (ex != null) {
                    log.error("Failed to send message to Kafka: {}", ex.getMessage());
                } else {
                    long count = messageCount.incrementAndGet();
                    long now = System.currentTimeMillis();

                    // 更新监控统计（每100条或每5秒更新一次）
                    if (count % 100 == 0 || (now - lastStatsUpdateTime.get()) > 5000) {
                        try {
                            updateKafkaMonitoringStats(count, now);
                        } catch (Exception e) {
                            log.warn("Failed to update Kafka monitoring stats: {}", e.getMessage());
                        }
                    }

                    if (count % 1000 == 0) {
                        log.info("Sent {} messages to Kafka", count);
                    }
                }
            });

            if (log.isDebugEnabled()) {
                log.debug("Trade Event: {} - Price: {}, Quantity: {}, Amount: {}",
                        tradeEvent.getSymbol(),
                        tradeEvent.getPrice(),
                        tradeEvent.getQuantity(),
                        tradeEvent.calculateAmount());
            }

        } catch (Exception e) {
            log.error("Error handling trade event: {}", e.getMessage());
            if (log.isDebugEnabled()) {
                log.debug("Trade event exception details", e);
            }
        }
    }

    private String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            return "okx";
        }
        String normalized = source.trim().toLowerCase();
        if ("okx".equals(normalized) || "binance".equals(normalized) || "bybit".equals(normalized)) {
            return normalized;
        }
        return "okx";
    }

    private BigDecimal computeDqScore(TradeEvent event) {
        BigDecimal score = BigDecimal.ONE;
        if (event.getPrice() == null || event.getPrice().compareTo(BigDecimal.ZERO) <= 0
                || event.getQuantity() == null || event.getQuantity().compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO;
        }
        long latency = event.getLatencyMs() == null ? 0L : event.getLatencyMs();
        if (latency > 2000) {
            score = score.subtract(new BigDecimal("0.30"));
        } else if (latency > 1000) {
            score = score.subtract(new BigDecimal("0.20"));
        } else if (latency > 500) {
            score = score.subtract(new BigDecimal("0.10"));
        }
        if (score.compareTo(BigDecimal.ZERO) < 0) {
            score = BigDecimal.ZERO;
        }
        return score.setScale(4, RoundingMode.HALF_UP);
    }

    private void updateSourceMarketState(String symbol, String source, TradeEvent event) {
        try {
            long now = System.currentTimeMillis();
            Map<String, Object> sourcePayload = new ConcurrentHashMap<>();
            sourcePayload.put("symbol", symbol);
            sourcePayload.put("sourceSymbol", event.getSourceSymbol());
            sourcePayload.put("source", source);
            sourcePayload.put("price", event.getPrice());
            sourcePayload.put("dqScore", event.getDqScore());
            sourcePayload.put("latencyMs", event.getLatencyMs() == null ? 0L : event.getLatencyMs());
            sourcePayload.put("eventTime", event.getEventTime());
            sourcePayload.put("ingestTime", now);

            String sourceStateKey = String.format("market:source:%s:%s", source, symbol);
            redisTemplate.opsForValue().set(sourceStateKey, sourcePayload, 2, java.util.concurrent.TimeUnit.MINUTES);

            String sourcePriceKey = String.format("market:price:%s:%s", source, symbol);
            redisTemplate.opsForValue().set(sourcePriceKey, event.getPrice(), 2, java.util.concurrent.TimeUnit.MINUTES);
            redisTemplate.opsForValue().set(String.format("market:dq:%s:%s", source, symbol),
                    event.getDqScore(), 2, java.util.concurrent.TimeUnit.MINUTES);
            redisTemplate.opsForValue().set(String.format("monitor:source:last_seen:%s:%s", source, symbol),
                    now, 5, java.util.concurrent.TimeUnit.MINUTES);
            redisTemplate.opsForValue().set(String.format("monitor:source:last_seen:%s", source),
                    now, 5, java.util.concurrent.TimeUnit.MINUTES);
            if (event.getSourceSymbol() != null && !event.getSourceSymbol().isBlank()) {
                redisTemplate.opsForValue().set(
                        String.format("monitor:source:last_seen:%s:%s", source, event.getSourceSymbol().trim()),
                        now, 5, java.util.concurrent.TimeUnit.MINUTES);
            }
        } catch (Exception e) {
            logRedisOperationFailure("source-state-update", source, symbol, e);
        }
    }

    private int updateFusedMarketState(String symbol) {
        List<SourceQuote> quotes = new ArrayList<>();
        for (String source : SOURCE_BASE_WEIGHTS.keySet()) {
            String sourceStateKey = String.format("market:source:%s:%s", source, symbol);
            Object raw = redisTemplate.opsForValue().get(sourceStateKey);
            SourceQuote quote = toSourceQuote(source, raw);
            if (quote != null) {
                quotes.add(quote);
            }
        }
        updateSourceCoverageMetrics(symbol, quotes);
        if (quotes.isEmpty()) {
            return 0;
        }

        BigDecimal fusedPrice = weightedMedianPrice(quotes);
        BigDecimal avgDq = quotes.stream()
                .map(SourceQuote::dqScore)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(new BigDecimal(quotes.size()), 8, RoundingMode.HALF_UP);
        int expectedSources = expectedSourcesForSymbol(symbol);
        BigDecimal coverage = coverageRatio(quotes.size(), expectedSources);
        BigDecimal confidence = avgDq.multiply(coverage).setScale(4, RoundingMode.HALF_UP);

        Map<String, Object> sourcePrices = new ConcurrentHashMap<>();
        Map<String, Object> sourceWeights = new ConcurrentHashMap<>();
        for (SourceQuote q : quotes) {
            sourcePrices.put(q.source(), q.price());
            sourceWeights.put(q.source(), q.weight());
        }

        Map<String, Object> fusedPayload = new ConcurrentHashMap<>();
        fusedPayload.put("stdSymbol", symbol);
        fusedPayload.put("fusedPrice", fusedPrice);
        fusedPayload.put("sourcePrices", sourcePrices);
        fusedPayload.put("sourceWeights", sourceWeights);
        fusedPayload.put("confidence", confidence);
        fusedPayload.put("timestamp", Instant.now().toString());

        redisTemplate.opsForValue().set("market:price:fused:" + symbol,
                fusedPrice, 2, java.util.concurrent.TimeUnit.MINUTES);
        redisTemplate.opsForValue().set("market:fused:" + symbol,
                fusedPayload, 2, java.util.concurrent.TimeUnit.MINUTES);
        redisTemplate.opsForValue().set("monitor:dq:avg_score", avgDq);
        return quotes.size();
    }

    private void updateSourceCoverageMetrics(String symbol, List<SourceQuote> quotes) {
        try {
            Set<String> expectedSourceSet = expectedSourceSetForSymbol(symbol);
            int expectedSources = expectedSourceSet.size();
            if (expectedSources <= 0) {
                expectedSourceSet = deriveFallbackExpectedSourceSet(quotes);
                expectedSources = expectedSourceSet.size();
            }

            Set<String> availableSources = new LinkedHashSet<>();
            for (SourceQuote quote : quotes) {
                if (expectedSourceSet.contains(quote.source())) {
                    availableSources.add(quote.source());
                }
            }

            Set<String> missingSources = new LinkedHashSet<>(expectedSourceSet);
            missingSources.removeAll(availableSources);

            int availableCount = availableSources.size();
            BigDecimal coverage = coverageRatio(availableCount, expectedSources);
            boolean degraded = !isCoverageHealthy(coverage);
            long now = System.currentTimeMillis();

            Map<String, Object> symbolPayload = new LinkedHashMap<>();
            symbolPayload.put("symbol", symbol);
            symbolPayload.put("expectedSources", expectedSources);
            symbolPayload.put("availableSources", availableCount);
            symbolPayload.put("coverage", coverage);
            symbolPayload.put("degraded", degraded);
            symbolPayload.put("expectedSourceList", new ArrayList<>(expectedSourceSet));
            symbolPayload.put("availableSourceList", new ArrayList<>(availableSources));
            symbolPayload.put("missingSourceList", new ArrayList<>(missingSources));
            symbolPayload.put("updatedAt", now);

            redisTemplate.opsForValue().set("monitor:source:health:symbol:" + symbol, symbolPayload,
                    5, java.util.concurrent.TimeUnit.MINUTES);
            redisTemplate.opsForValue().set("monitor:source:coverage:symbol:" + symbol, coverage,
                    5, java.util.concurrent.TimeUnit.MINUTES);
            redisTemplate.opsForValue().set("monitor:source:degraded:symbol:" + symbol, degraded ? 1 : 0,
                    5, java.util.concurrent.TimeUnit.MINUTES);

            symbolHealthCache.put(symbol,
                    new SymbolSourceHealth(expectedSources, availableCount, new LinkedHashSet<>(availableSources), now));
            updateGlobalSourceHealth(now);
        } catch (Exception e) {
            log.debug("Failed to update source coverage metrics: symbol={}, err={}", symbol, e.getMessage());
        }
    }

    private void updateGlobalSourceHealth(long now) {
        try {
            symbolHealthCache.entrySet().removeIf(entry -> now - entry.getValue().updatedAt() > sourceHealthStaleMs);

            Map<String, Integer> sourceActiveSymbols = new LinkedHashMap<>();
            for (String source : SOURCE_BASE_WEIGHTS.keySet()) {
                sourceActiveSymbols.put(source, 0);
            }

            int totalSymbols = 0;
            int healthySymbols = 0;
            int degradedSymbols = 0;
            int maxExpectedSources = 0;
            int totalExpectedSources = 0;
            BigDecimal coverageSum = BigDecimal.ZERO;

            for (Map.Entry<String, SymbolSourceHealth> entry : symbolHealthCache.entrySet()) {
                SymbolSourceHealth health = entry.getValue();
                if (health.expectedSources() <= 0) {
                    continue;
                }
                totalSymbols++;
                maxExpectedSources = Math.max(maxExpectedSources, health.expectedSources());
                totalExpectedSources += health.expectedSources();
                BigDecimal symbolCoverage = coverageRatio(health.availableSources(), health.expectedSources());
                coverageSum = coverageSum.add(symbolCoverage);

                if (isCoverageHealthy(symbolCoverage)) {
                    healthySymbols++;
                } else {
                    degradedSymbols++;
                }

                for (String source : health.availableSourceSet()) {
                    sourceActiveSymbols.computeIfPresent(source, (k, v) -> v + 1);
                }
            }

            BigDecimal globalCoverage = totalSymbols > 0
                    ? coverageSum.divide(new BigDecimal(totalSymbols), 4, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("trackedSymbols", trackedSymbols.size());
            payload.put("activeSymbols", totalSymbols);
            payload.put("expectedSources", maxExpectedSources > 0 ? maxExpectedSources : fallbackExpectedSourceCount());
            payload.put("avgExpectedSources", totalSymbols > 0
                    ? new BigDecimal(totalExpectedSources).divide(new BigDecimal(totalSymbols), 2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO);
            payload.put("healthySymbols", healthySymbols);
            payload.put("degradedSymbols", degradedSymbols);
            payload.put("globalCoverage", globalCoverage);
            payload.put("minHealthyCoverage", minHealthyCoverage);
            payload.put("coverageMode", "dynamicExpectedSources");
            payload.put("sourceActiveSymbols", sourceActiveSymbols);
            payload.put("updatedAt", now);

            redisTemplate.opsForValue().set("monitor:source:health:global", payload,
                    5, java.util.concurrent.TimeUnit.MINUTES);
            redisTemplate.opsForValue().set("monitor:source:coverage:global", globalCoverage,
                    5, java.util.concurrent.TimeUnit.MINUTES);
            redisTemplate.opsForValue().set("monitor:source:degraded_symbols", degradedSymbols,
                    5, java.util.concurrent.TimeUnit.MINUTES);
        } catch (Exception e) {
            log.debug("Failed to update global source health: {}", e.getMessage());
        }
    }

    private BigDecimal coverageRatio(int available, int expected) {
        if (expected <= 0) {
            return BigDecimal.ZERO;
        }
        int safeAvailable = Math.max(0, Math.min(available, expected));
        return new BigDecimal(safeAvailable)
                .divide(new BigDecimal(expected), 4, RoundingMode.HALF_UP);
    }

    private boolean isCoverageHealthy(BigDecimal coverage) {
        if (coverage == null || minHealthyCoverage == null) {
            return false;
        }
        return coverage.add(COVERAGE_EPSILON).compareTo(minHealthyCoverage) >= 0;
    }

    private SourceQuote toSourceQuote(String source, Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        BigDecimal price = toBigDecimal(map.get("price"));
        if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        BigDecimal dqScore = toBigDecimal(map.get("dqScore"));
        if (dqScore == null || dqScore.compareTo(BigDecimal.ZERO) <= 0) {
            dqScore = new BigDecimal("0.70");
        }
        BigDecimal base = SOURCE_BASE_WEIGHTS.getOrDefault(source, BigDecimal.ONE);
        BigDecimal weight = base.multiply(dqScore);
        return new SourceQuote(source, price, dqScore, weight);
    }

    private BigDecimal weightedMedianPrice(List<SourceQuote> quotes) {
        if (quotes == null || quotes.isEmpty()) {
            return BigDecimal.ZERO;
        }
        List<FusionCalculator.WeightedPrice> weights = quotes.stream()
                .map(q -> new FusionCalculator.WeightedPrice(q.price(), q.weight()))
                .toList();
        return FusionCalculator.weightedMedianPrice(weights);
    }

    private void updateLatencyMetrics(TradeEvent tradeEvent) {
        try {
            long sourceToFused = tradeEvent.getLatencyMs() == null ? 0L : tradeEvent.getLatencyMs();
            long sourceToAlert = sourceToFused + 900L;
            long smoothedFused = smoothMetric("monitor:latency:source_to_fused:p95", sourceToFused);
            long smoothedAlert = smoothMetric("monitor:latency:source_to_alert:p95", sourceToAlert);
            redisTemplate.opsForValue().set("monitor:latency:source_to_fused:p95", smoothedFused);
            redisTemplate.opsForValue().set("monitor:latency:source_to_alert:p95", smoothedAlert);
        } catch (Exception e) {
            log.debug("Failed to update latency metrics: {}", e.getMessage());
        }
    }

    private void updateDqMetrics(String symbol, TradeEvent event, int availableSources) {
        try {
            long total = redisTemplate.opsForValue().increment("monitor:dq:total", 1L);
            boolean outlier = isOutlier(symbol, event);
            long outliers = outlier ? redisTemplate.opsForValue().increment("monitor:dq:outliers", 1L)
                    : toLong(redisTemplate.opsForValue().get("monitor:dq:outliers"));

            double outlierRate = total > 0 ? (double) outliers / total : 0.0;
            redisTemplate.opsForValue().set("monitor:dq:outlier_rate", String.format("%.6f", outlierRate));

            SymbolSourceHealth health = symbolHealthCache.get(symbol);
            int expectedSources = health != null ? health.expectedSources() : expectedSourcesForSymbol(symbol);
            int observedSources = health != null ? health.availableSources() : Math.max(0, availableSources);
            int clampedSources = Math.max(0, Math.min(observedSources, expectedSources));
            double missingRate = expectedSources > 0 ? (double) (expectedSources - clampedSources) / expectedSources
                    : 0.0;
            redisTemplate.opsForValue().set("monitor:dq:missing_rate", String.format("%.6f", missingRate));
        } catch (Exception e) {
            log.debug("Failed to update DQ metrics: {}", e.getMessage());
        }
    }

    private boolean isOutlier(String symbol, TradeEvent event) {
        try {
            Object fusedObj = redisTemplate.opsForValue().get("market:price:fused:" + symbol);
            BigDecimal fused = toBigDecimal(fusedObj);
            if (fused == null || fused.compareTo(BigDecimal.ZERO) <= 0) {
                return false;
            }
            BigDecimal price = event.getPrice();
            if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
                return true;
            }
            BigDecimal diff = price.subtract(fused).abs();
            BigDecimal deviation = diff.divide(fused, 8, RoundingMode.HALF_UP);
            return deviation.compareTo(new BigDecimal("0.03")) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private long toLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (Exception e) {
            return 0L;
        }
    }

    private long smoothMetric(String key, long newValue) {
        Object raw = redisTemplate.opsForValue().get(key);
        long prev = 0L;
        if (raw instanceof Number number) {
            prev = number.longValue();
        } else if (raw != null) {
            try {
                prev = Long.parseLong(String.valueOf(raw));
            } catch (Exception ignore) {
                prev = 0L;
            }
        }
        if (prev <= 0) {
            return newValue;
        }
        return Math.round(prev * 0.8 + newValue * 0.2);
    }

    private BigDecimal toBigDecimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (Exception e) {
            return null;
        }
    }

    private void markRedisOperationSuccess() {
        if (redisUnavailable.compareAndSet(true, false)) {
            long failures = redisFailureCounter.getAndSet(0L);
            log.info("Redis connectivity recovered; recentFailureCount={}", failures);
        }
    }

    private void logRedisOperationFailure(String stage, String source, String symbol, Exception e) {
        redisUnavailable.set(true);
        long now = System.currentTimeMillis();
        long count = redisFailureCounter.incrementAndGet();
        long last = lastRedisFailureLogTs.get();
        long interval = Math.max(1000L, redisErrorLogIntervalMs);

        if ((now - last) >= interval && lastRedisFailureLogTs.compareAndSet(last, now)) {
            long failuresInWindow = Math.max(count, redisFailureCounter.getAndSet(0L));
            log.warn(
                    "Redis unavailable during {} (source={}, symbol={}), failuresInWindow={}, windowMs={}, latestErr={}",
                    stage,
                    source,
                    symbol,
                    failuresInWindow,
                    interval,
                    e.getMessage());
            return;
        }

        if (log.isDebugEnabled()) {
            log.debug("Redis failure suppressed during {} (source={}, symbol={}): {}",
                    stage,
                    source,
                    symbol,
                    e.getMessage());
        }
    }

    private record SourceQuote(String source, BigDecimal price, BigDecimal dqScore, BigDecimal weight) {
    }

    private List<String> resolveSymbols(String exchange, List<String> fallback) {
        List<String> mapped = symbolMappingClient.getSourceSymbols(exchange);
        if (mapped != null && !mapped.isEmpty()) {
            return mapped;
        }
        return fallback == null ? List.of() : fallback;
    }

    private void refreshExpectedSourceCoverageBaseline(List<String> okxSymbols, List<String> binanceSymbols,
            List<String> bybitSymbols) {
        expectedStdSymbolsBySource.put("okx", buildExpectedStdSymbolSet("okx", okxSymbols));
        if (binanceProperties.isEnabled()) {
            expectedStdSymbolsBySource.put("binance", buildExpectedStdSymbolSet("binance", binanceSymbols));
        } else {
            expectedStdSymbolsBySource.remove("binance");
        }
        if (bybitProperties.isEnabled()) {
            expectedStdSymbolsBySource.put("bybit", buildExpectedStdSymbolSet("bybit", bybitSymbols));
        } else {
            expectedStdSymbolsBySource.remove("bybit");
        }
    }

    private Set<String> buildExpectedStdSymbolSet(String source, List<String> sourceSymbols) {
        Set<String> result = new LinkedHashSet<>();
        if (sourceSymbols == null || sourceSymbols.isEmpty()) {
            return result;
        }
        for (String sourceSymbol : sourceSymbols) {
            if (sourceSymbol == null || sourceSymbol.isBlank()) {
                continue;
            }
            String std = symbolMappingClient.mapStdSymbol(source, sourceSymbol);
            if (std == null || std.isBlank()) {
                std = normalizeToStdSymbol(sourceSymbol);
            }
            if (std != null && !std.isBlank()) {
                result.add(std);
            }
        }
        return result;
    }

    private Set<String> expectedSourceSetForSymbol(String stdSymbol) {
        String normalized = normalizeToStdSymbol(stdSymbol);
        Set<String> expectedSources = new LinkedHashSet<>();
        if (normalized != null && !normalized.isBlank()) {
            for (Map.Entry<String, Set<String>> entry : expectedStdSymbolsBySource.entrySet()) {
                Set<String> symbols = entry.getValue();
                String source = entry.getKey();
                if ("binance".equals(source) && isBinanceSourceSuppressedForSymbol(normalized)) {
                    continue;
                }
                if (symbols != null && symbols.contains(normalized) && isSourceEnabled(source)) {
                    expectedSources.add(source);
                }
            }
        }
        if (!expectedSources.isEmpty()) {
            return expectedSources;
        }

        expectedSources.add("okx");
        return expectedSources;
    }

    private int expectedSourcesForSymbol(String stdSymbol) {
        return Math.max(1, expectedSourceSetForSymbol(stdSymbol).size());
    }

    private int fallbackExpectedSourceCount() {
        int activeCount = activeSourcesByHeartbeat().size();
        return Math.max(1, activeCount);
    }

    private Set<String> deriveFallbackExpectedSourceSet(List<SourceQuote> quotes) {
        Set<String> expected = new LinkedHashSet<>();
        if (quotes != null) {
            for (SourceQuote quote : quotes) {
                if (quote != null && quote.source() != null && !quote.source().isBlank()) {
                    expected.add(quote.source());
                }
            }
        }
        if (!expected.isEmpty()) {
            return expected;
        }
        expected.addAll(activeSourcesByHeartbeat());
        if (!expected.isEmpty()) {
            return expected;
        }
        expected.add("okx");
        return expected;
    }

    private Set<String> activeSourcesByHeartbeat() {
        Set<String> active = new LinkedHashSet<>();
        long now = System.currentTimeMillis();
        for (String source : SOURCE_BASE_WEIGHTS.keySet()) {
            if (!isSourceEnabled(source)) {
                continue;
            }
            long lastSeen = toLong(redisTemplate.opsForValue().get(String.format("monitor:source:last_seen:%s", source)));
            if (lastSeen > 0 && (now - lastSeen) <= sourceHealthStaleMs) {
                active.add(source);
            }
        }
        return active;
    }

    private boolean isSourceEnabled(String source) {
        if (source == null || source.isBlank()) {
            return false;
        }
        return switch (source.toLowerCase()) {
            case "okx" -> true;
            case "binance" -> binanceProperties.isEnabled();
            case "bybit" -> bybitProperties.isEnabled();
            default -> false;
        };
    }

    private String normalizeToStdSymbol(String rawSymbol) {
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

    /**
     * 启动连接守护线程
     * <p>
     * 每 30 秒轮询一次，检查所有客户端状态。若发现断连，则触发重连逻辑。
     * 该线程为 Daemon 线程，不阻止 JVM 关闭。
     * </p>
     */
    private void startMonitoringThread() {
        Thread monitorThread = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(30000); // 每30秒检查一次
                    refreshExpectedSourceCoverageBaseline(
                            resolveSymbols("okx", okxApiProperties.getSymbols()),
                            resolveSymbols("binance", binanceProperties.getSymbols()),
                            resolveSymbols("bybit", bybitProperties.getSymbols()));

                    log.info("=== Exchange WebSocket Connection Status Check ===");
                    List<String> okxSymbols = resolveSymbols("okx", okxApiProperties.getSymbols());
                    if (okxSymbols != null) {
                        for (String symbol : okxSymbols) {
                            String key = symbol.trim();
                            OkxWebSocketClient client = clientMap.get(key);

                            boolean needsReconnect = false;
                            if (client == null) {
                                needsReconnect = true;
                                log.warn("Client for {} is missing", key);
                            } else if (client.isClosed()) {
                                needsReconnect = true;
                                log.warn("Client for {} is closed", key);
                            } else if (!client.isOpen()) {
                                // 可能是正在连接中，或者其他状态
                                log.info("Client for {} state: {}", key, client.getReadyState());
                            } else if (isSourceStale("okx", key, sourceReconnectStaleMs)) {
                                needsReconnect = true;
                                log.warn("OKX source stale detected for {}, reconnecting", key);
                            }

                            if (needsReconnect) {
                                log.info("Attempting to reconnect for {}", key);
                                try {
                                    connectToSymbol(key);
                                } catch (Exception e) {
                                    log.error("Reconnection failed for {}: {}", key, e.getMessage());
                                }
                            }
                        }
                    }

                    List<String> binanceSymbols = resolveSymbols("binance", binanceProperties.getSymbols());
                    if (binanceProperties.isEnabled() && binanceSymbols != null) {
                        for (String symbol : binanceSymbols) {
                            String key = normalizeBinanceSubscriptionSymbol(symbol);
                            String stdSymbol = resolveBinanceStdSymbol(key);
                            if (isBinanceSourceSuppressedForSymbol(stdSymbol)) {
                                if (log.isDebugEnabled()) {
                                    log.debug("Binance source suppressed for symbol={}, skip monitor reconnect", stdSymbol);
                                }
                                continue;
                            }
                            BinanceWebSocketClient client = binanceClientMap.get(key);
                            boolean needsReconnect = false;
                            if (client == null) {
                                needsReconnect = true;
                            } else if (client.isClosed()) {
                                needsReconnect = true;
                            } else if (client.isOpen() && isSourceStale("binance", key, sourceReconnectStaleMs)) {
                                markBinanceSymbolStale(key, stdSymbol);
                                needsReconnect = true;
                                log.warn("Binance source stale detected for {}, reconnecting", key);
                            } else if (client != null && client.isOpen()) {
                                resetBinanceStaleCycle(key);
                            }

                            if (needsReconnect) {
                                if (isBinanceReconnectBackoffActive(key)) {
                                    if (log.isDebugEnabled()) {
                                        log.debug("Binance reconnect in backoff: symbol={}, remainingMs={}",
                                                key,
                                                remainingBinanceReconnectBackoffMs(key));
                                    }
                                    continue;
                                }
                                log.info("Attempting Binance reconnect for {}", key);
                                try {
                                    connectToBinanceSymbol(key);
                                } catch (Exception e) {
                                    log.error("Binance reconnection failed for {}: {}", key, e.getMessage());
                                }
                            }
                        }
                    }

                    if (bybitProperties.isEnabled()) {
                        boolean needsReconnect = bybitClient == null || bybitClient.isClosed();
                        if (!needsReconnect && bybitClient != null && bybitClient.isOpen()) {
                            List<String> bybitSymbols = resolveSymbols("bybit", bybitProperties.getSymbols());
                            boolean allStale = bybitSymbols != null && !bybitSymbols.isEmpty();
                            if (allStale) {
                                for (String symbol : bybitSymbols) {
                                    if (!isSourceStale("bybit", symbol, sourceReconnectStaleMs)) {
                                        allStale = false;
                                        break;
                                    }
                                }
                            }
                            if (allStale) {
                                needsReconnect = true;
                                log.warn("Bybit source stale detected for all symbols, reconnecting");
                            }
                        }
                        if (needsReconnect) {
                            log.info("Attempting Bybit reconnect");
                            try {
                                List<String> bybitSymbols = resolveSymbols("bybit", bybitProperties.getSymbols());
                                connectToBybit(bybitSymbols == null ? List.of() : bybitSymbols);
                            } catch (Exception e) {
                                log.error("Bybit reconnection failed: {}", e.getMessage());
                            }
                        }
                    }

                    log.info("Total messages processed: {}", messageCount.get());
                    log.info("=========================================");

                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    log.error("Monitor thread error: {}", e.getMessage());
                }
            }
        });

        monitorThread.setName("Exchange-WebSocket-Monitor");
        monitorThread.setDaemon(true);
        monitorThread.start();

        log.info("Exchange monitoring thread started");
    }

    /**
     * 关闭所有WebSocket连接
     */
    @PreDestroy
    public void shutdown() {
        log.info("Shutting down Data Collector Service...");

        clientMap.forEach((symbol, client) -> {
            try {
                log.info("Closing WebSocket connection for: {}", symbol);
                client.close();
            } catch (Exception e) {
                log.error("Error closing WebSocket for {}: {}", symbol, e.getMessage());
            }
        });
        binanceClientMap.forEach((symbol, client) -> {
            try {
                log.info("Closing Binance WebSocket connection for: {}", symbol);
                client.close();
            } catch (Exception e) {
                log.error("Error closing Binance WebSocket for {}: {}", symbol, e.getMessage());
            }
        });
        if (bybitClient != null) {
            try {
                log.info("Closing Bybit WebSocket connection");
                bybitClient.close();
            } catch (Exception e) {
                log.error("Error closing Bybit WebSocket: {}", e.getMessage());
            }
        }

        clientMap.clear();
        binanceClientMap.clear();
        binancePreferredEndpointBySymbol.clear();
        binanceEndpointPenaltyUntilBySymbol.clear();
        binanceEndpointPenaltyUntilGlobal.clear();
        binanceReconnectFailuresBySymbol.clear();
        binanceNextRetryAtBySymbol.clear();
        binanceStaleCyclesBySymbol.clear();
        binanceSourceSuppressedUntilByStdSymbol.clear();
        bybitClient = null;
        trackedSymbols.clear();
        symbolHealthCache.clear();
        log.info("Data Collector Service shutdown complete. Total messages: {}", messageCount.get());
    }

    /**
     * 更新Kafka监控统计到Redis
     */
    private void updateKafkaMonitoringStats(long totalCount, long currentTime) {
        try {
            long previousTime = lastStatsUpdateTime.getAndSet(currentTime);
            long previousCount = lastStatsMessageCount.getAndSet(totalCount);
            double messagesPerSecond = computeMessagesPerSecond(previousCount, totalCount, previousTime, currentTime);

            // 更新Redis监控统计
            redisTemplate.opsForValue().set("monitor:kafka:messages_received", totalCount);
            redisTemplate.opsForValue().set("monitor:kafka:messages_per_second", messagesPerSecond);
            redisTemplate.opsForValue().set("monitor:kafka:last_message_time", currentTime);
            redisTemplate.opsForValue().set("monitor:kafka:status", "RUNNING");

            log.debug("Updated Kafka monitoring stats: total={}, rate={}/s",
                    totalCount, String.format("%.2f", messagesPerSecond));
        } catch (Exception e) {
            log.warn("Failed to update Kafka monitoring stats: {}", e.getMessage());
        }
    }

    static double computeMessagesPerSecond(long previousCount, long currentCount, long previousTimeMs, long currentTimeMs) {
        long deltaCount = currentCount - previousCount;
        long deltaTimeMs = currentTimeMs - previousTimeMs;
        if (deltaCount <= 0 || deltaTimeMs <= 0) {
            return 0.0d;
        }
        return (deltaCount * 1000.0d) / deltaTimeMs;
    }

    /**
     * 获取连接状态
     */
    public Map<String, Object> getConnectionStatus() {
        Map<String, Object> status = new ConcurrentHashMap<>();
        int bybitCount = (bybitClient != null && bybitClient.isOpen()) ? 1 : 0;
        status.put("totalConnections", clientMap.size() + binanceClientMap.size() + bybitCount);
        status.put("messagesProcessed", messageCount.get());

        Map<String, String> connectionDetails = new ConcurrentHashMap<>();
        clientMap.forEach((symbol, client) -> {
            connectionDetails.put("OKX:" + symbol, client.getReadyState().toString());
        });
        binanceClientMap.forEach((symbol, client) -> {
            connectionDetails.put("BINANCE:" + symbol, client.getReadyState().toString());
        });
        if (bybitClient != null) {
            connectionDetails.put("BYBIT", bybitClient.getReadyState().toString());
        }
        status.put("connections", connectionDetails);

        return status;
    }

    private List<String> buildBinanceEndpointCandidates() {
        Set<String> endpoints = new LinkedHashSet<>();
        String primary = binanceProperties.getBaseUrl();
        if (primary == null || primary.isBlank()) {
            primary = DEFAULT_BINANCE_WS_BASE_URL;
        }
        endpoints.add(primary.trim());

        List<String> fallbacks = binanceProperties.getFallbackBaseUrls();
        if (fallbacks != null) {
            for (String fallback : fallbacks) {
                if (fallback != null && !fallback.isBlank()) {
                    endpoints.add(fallback.trim());
                }
            }
        }
        endpoints.add("wss://data-stream.binance.vision");
        endpoints.add("wss://stream.binance.us:9443");
        return new ArrayList<>(endpoints);
    }

    private List<String> buildBinanceEndpointCandidatesForSymbol(String symbol) {
        LinkedHashSet<String> endpoints = new LinkedHashSet<>();
        String preferred = binancePreferredEndpointBySymbol.get(symbol);
        if (preferred != null && !preferred.isBlank()) {
            endpoints.add(preferred);
        }
        endpoints.addAll(buildBinanceEndpointCandidates());
        return new ArrayList<>(endpoints);
    }

    private boolean isBinanceEndpointAllowedForSymbol(String symbol, String endpoint) {
        long now = System.currentTimeMillis();

        Long globalUntil = binanceEndpointPenaltyUntilGlobal.get(endpoint);
        if (globalUntil != null) {
            if (globalUntil > now) {
                return false;
            }
            binanceEndpointPenaltyUntilGlobal.remove(endpoint, globalUntil);
        }

        Map<String, Long> symbolPenaltyMap = binanceEndpointPenaltyUntilBySymbol.get(symbol);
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

    private void markBinanceEndpointSuccess(String symbol, String endpoint) {
        if (symbol == null || symbol.isBlank() || endpoint == null || endpoint.isBlank()) {
            return;
        }
        binancePreferredEndpointBySymbol.put(symbol, endpoint);
        binanceReconnectFailuresBySymbol.remove(symbol);
        binanceNextRetryAtBySymbol.remove(symbol);
        Map<String, Long> symbolPenaltyMap = binanceEndpointPenaltyUntilBySymbol.get(symbol);
        if (symbolPenaltyMap != null) {
            symbolPenaltyMap.remove(endpoint);
        }
    }

    private void markBinanceSymbolFresh(String sourceSymbol, String stdSymbol) {
        String normalizedSource = normalizeBinanceSubscriptionSymbol(sourceSymbol);
        if (!normalizedSource.isBlank()) {
            resetBinanceStaleCycle(normalizedSource);
        }
        String normalizedStd = normalizeToStdSymbol(stdSymbol);
        if (normalizedStd != null && !normalizedStd.isBlank()) {
            binanceSourceSuppressedUntilByStdSymbol.remove(normalizedStd);
        }
    }

    private void resetBinanceStaleCycle(String sourceSymbol) {
        if (sourceSymbol == null || sourceSymbol.isBlank()) {
            return;
        }
        binanceStaleCyclesBySymbol.remove(sourceSymbol);
    }

    private void markBinanceSymbolStale(String sourceSymbol, String stdSymbol) {
        if (sourceSymbol == null || sourceSymbol.isBlank()) {
            return;
        }
        int staleCycles = binanceStaleCyclesBySymbol.merge(sourceSymbol, 1, Integer::sum);
        int threshold = Math.max(1, binanceProperties.getSymbolAvailabilityStaleThreshold());
        if (staleCycles < threshold) {
            return;
        }
        String resolvedStdSymbol = normalizeToStdSymbol(stdSymbol);
        if (resolvedStdSymbol == null || resolvedStdSymbol.isBlank()) {
            resolvedStdSymbol = resolveBinanceStdSymbol(sourceSymbol);
        }
        if (resolvedStdSymbol == null || resolvedStdSymbol.isBlank()) {
            return;
        }
        long suppressMs = Math.max(60000L, binanceProperties.getSymbolAvailabilitySuppressMs());
        long suppressUntil = System.currentTimeMillis() + suppressMs;
        binanceSourceSuppressedUntilByStdSymbol.put(resolvedStdSymbol, suppressUntil);
        log.warn("Binance symbol availability suppressed: sourceSymbol={}, stdSymbol={}, staleCycles={}, suppressMs={}",
                sourceSymbol, resolvedStdSymbol, staleCycles, suppressMs);
    }

    private String resolveBinanceStdSymbol(String sourceSymbol) {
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

    private boolean isBinanceSourceSuppressedForSymbol(String stdSymbol) {
        String normalized = normalizeToStdSymbol(stdSymbol);
        if (normalized == null || normalized.isBlank()) {
            return false;
        }
        Long until = binanceSourceSuppressedUntilByStdSymbol.get(normalized);
        if (until == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (until > now) {
            return true;
        }
        binanceSourceSuppressedUntilByStdSymbol.remove(normalized, until);
        return false;
    }

    private void markBinanceEndpointFailure(String symbol, String endpoint, Exception exception) {
        String err = exception == null ? "" : String.valueOf(exception.getMessage());
        if (endpoint == null || endpoint.isBlank()) {
            return;
        }
        long now = System.currentTimeMillis();

        if (isBinanceRegionalRestrictionError(err)) {
            long penaltyMs = Math.max(30000L, binanceProperties.getEndpointPenaltyMs());
            binanceEndpointPenaltyUntilGlobal.put(endpoint, now + penaltyMs);
            log.warn("Binance endpoint {} marked unavailable for {}ms due to region restriction: {}",
                    endpoint,
                    penaltyMs,
                    abbreviateError(err));
        }

        if (symbol != null && !symbol.isBlank() && isBinanceSymbolConstraintError(err)) {
            long penaltyMs = Math.max(30000L, binanceProperties.getSymbolEndpointPenaltyMs());
            binanceEndpointPenaltyUntilBySymbol
                    .computeIfAbsent(symbol, key -> new ConcurrentHashMap<>())
                    .put(endpoint, now + penaltyMs);
            log.info("Binance endpoint {} penalized for symbol {} during {}ms: {}",
                    endpoint,
                    symbol,
                    penaltyMs,
                    abbreviateError(err));
        }
    }

    private boolean isBinanceReconnectBackoffActive(String symbol) {
        Long nextRetry = binanceNextRetryAtBySymbol.get(symbol);
        return nextRetry != null && nextRetry > System.currentTimeMillis();
    }

    private long remainingBinanceReconnectBackoffMs(String symbol) {
        Long nextRetry = binanceNextRetryAtBySymbol.get(symbol);
        if (nextRetry == null) {
            return 0L;
        }
        return Math.max(0L, nextRetry - System.currentTimeMillis());
    }

    private void scheduleBinanceReconnectBackoff(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return;
        }
        int failures = binanceReconnectFailuresBySymbol.merge(symbol, 1, Integer::sum);
        long backoffMs = computeBinanceBackoffMs(failures);
        long nextRetryAt = System.currentTimeMillis() + backoffMs;
        binanceNextRetryAtBySymbol.put(symbol, nextRetryAt);
        log.warn("Binance reconnect backoff scheduled: symbol={}, failures={}, backoffMs={}",
                symbol, failures, backoffMs);

        int threshold = Math.max(1, binanceProperties.getSymbolAvailabilityStaleThreshold());
        if (failures >= threshold) {
            String stdSymbol = resolveBinanceStdSymbol(symbol);
            if (stdSymbol != null && !stdSymbol.isBlank()) {
                long suppressMs = Math.max(60000L, binanceProperties.getSymbolAvailabilitySuppressMs());
                binanceSourceSuppressedUntilByStdSymbol.put(stdSymbol, System.currentTimeMillis() + suppressMs);
                log.warn("Binance symbol suppressed after repeated connect failures: symbol={}, stdSymbol={}, failures={}, suppressMs={}",
                        symbol, stdSymbol, failures, suppressMs);
            }
        }
    }

    private long computeBinanceBackoffMs(int failures) {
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

    private String buildBinanceWsUrl(String baseUrl, String symbol) {
        String raw = symbol.replace("-", "").toLowerCase();
        return baseUrl.endsWith("/") ? baseUrl + "ws/" + raw + "@trade" : baseUrl + "/ws/" + raw + "@trade";
    }

    private String normalizeBinanceSubscriptionSymbol(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            return "";
        }
        return symbol.replace("-", "").trim().toUpperCase();
    }

    private boolean isSourceStale(String source, String sourceSymbol, long staleMs) {
        try {
            long now = System.currentTimeMillis();
            long symbolLastSeen = 0L;

            String normalizedSourceSymbol = sourceSymbol == null ? "" : sourceSymbol.trim();
            if (!normalizedSourceSymbol.isBlank()) {
                String stdSymbol = symbolMappingClient.mapStdSymbol(source, normalizedSourceSymbol);
                if (stdSymbol != null && !stdSymbol.isBlank()) {
                    symbolLastSeen = Math.max(symbolLastSeen, toLong(redisTemplate.opsForValue()
                            .get(String.format("monitor:source:last_seen:%s:%s", source, stdSymbol))));
                }
                symbolLastSeen = Math.max(symbolLastSeen, toLong(redisTemplate.opsForValue()
                        .get(String.format("monitor:source:last_seen:%s:%s", source, normalizedSourceSymbol))));
            }

            if (symbolLastSeen > 0L) {
                return (now - symbolLastSeen) > staleMs;
            }

            long globalLastSeen = toLong(redisTemplate.opsForValue()
                    .get(String.format("monitor:source:last_seen:%s", source)));
            if (globalLastSeen <= 0L) {
                return false;
            }
            // 源已经有心跳但当前symbol没有独立心跳，视为该symbol stale。
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private record SymbolSourceHealth(int expectedSources, int availableSources, Set<String> availableSourceSet,
            long updatedAt) {
    }
}
