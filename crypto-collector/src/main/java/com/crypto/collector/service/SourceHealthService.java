package com.crypto.collector.service;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.constants.SourceConstants;
import com.crypto.common.utils.MonitoringUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 数据源健康度管理服务
 * <p>
 * 负责跟踪每个交易对的预期数据源集合、实际覆盖率、全局健康状态，
 * 以及判断某数据源/交易对是否已过期（stale）。
 * </p>
 */
@Slf4j
@Service
public class SourceHealthService {

    private static final BigDecimal COVERAGE_EPSILON = new BigDecimal("0.0001");

    private static final Map<String, BigDecimal> SOURCE_BASE_WEIGHTS = SourceConstants.SOURCE_BASE_WEIGHTS;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final StringRedisTemplate redisTemplate;
    private final SymbolMappingClient symbolMappingClient;
    private final BinanceProperties binanceProperties;
    private final BybitProperties bybitProperties;
    private final BinanceEndpointManager binanceEndpointManager;

    @Value("${collector.source-health.min-healthy-coverage:0.666}")
    private BigDecimal minHealthyCoverage;

    @Value("${collector.source-health.health-stale-ms:180000}")
    private long sourceHealthStaleMs;

    private final Map<String, SymbolSourceHealth> symbolHealthCache = new ConcurrentHashMap<>();
    /** 一次发布完整订阅基线；空 Map 表示尚未建立，含空集合表示明确的空订阅计划。 */
    private volatile Map<String, Set<String>> expectedStdSymbolsBySource = Map.of();

    /** Reference to the tracked-symbols set owned by DataCollectorService. */
    private volatile Set<String> trackedSymbols = ConcurrentHashMap.newKeySet();

    public SourceHealthService(StringRedisTemplate redisTemplate,
                               SymbolMappingClient symbolMappingClient,
                               BinanceProperties binanceProperties,
                               BybitProperties bybitProperties,
                               BinanceEndpointManager binanceEndpointManager) {
        this.redisTemplate = redisTemplate;
        this.symbolMappingClient = symbolMappingClient;
        this.binanceProperties = binanceProperties;
        this.bybitProperties = bybitProperties;
        this.binanceEndpointManager = binanceEndpointManager;
    }

    // ─── public API ──────────────────────────────────────────────────

    /**
     * Allow the owning service to share its tracked-symbols set so that
     * {@link #updateGlobalSourceHealth(long)} can report the total count.
     */
    @SuppressFBWarnings(value = "EI_EXPOSE_REP2",
            justification = "DataCollectorService 唯一持有并更新并发集合，此处必须实时观察其变化，不能复制快照")
    public void setTrackedSymbols(Set<String> trackedSymbols) {
        this.trackedSymbols = trackedSymbols;
    }

    public void updateSourceCoverageMetrics(String symbol, List<SourceQuote> quotes) {
        try {
            Map<String, Set<String>> sourcePlan = expectedStdSymbolsBySource;
            Set<String> expectedSourceSet = expectedSourceSetForSymbol(symbol, sourcePlan);
            int expectedSources = expectedSourceSet.size();
            if (expectedSources <= 0) {
                if (!sourcePlan.isEmpty()) return;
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

            redisTemplate.opsForValue().set(RedisKeys.buildSourceHealthSymbolKey(symbol), toJson(symbolPayload),
                    5, TimeUnit.MINUTES);
            redisTemplate.opsForValue().set(RedisKeys.buildSourceCoverageSymbolKey(symbol), coverage.toPlainString(),
                    5, TimeUnit.MINUTES);
            redisTemplate.opsForValue().set(RedisKeys.buildSourceDegradedSymbolKey(symbol), degraded ? "1" : "0",
                    5, TimeUnit.MINUTES);

            symbolHealthCache.put(symbol,
                    new SymbolSourceHealth(expectedSources, availableCount, availableSources, now, sourcePlan));
            updateGlobalSourceHealth(now);
        } catch (Exception e) {
            log.warn("Failed to update source coverage metrics: symbol={}, err={}", symbol, e.getMessage());
        }
    }

    public synchronized void updateGlobalSourceHealth(long now) {
        try {
            Map<String, Set<String>> sourcePlan = expectedStdSymbolsBySource;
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

            for (SymbolSourceHealth health : currentObservations(now, sourcePlan)) {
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

            BigDecimal globalCoverage = meanCoverage(coverageSum, totalSymbols);

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("trackedSymbols", trackedSymbols.size());
            payload.put("activeSymbols", totalSymbols);
            payload.put("expectedSources", totalSymbols > 0 ? maxExpectedSources : null);
            payload.put("avgExpectedSources", totalSymbols > 0
                    ? new BigDecimal(totalExpectedSources).divide(new BigDecimal(totalSymbols), 2, RoundingMode.HALF_UP)
                    : null);
            payload.put("healthySymbols", healthySymbols);
            payload.put("degradedSymbols", degradedSymbols);
            payload.put("globalCoverage", globalCoverage);
            payload.put("minHealthyCoverage", minHealthyCoverage);
            payload.put("coverageMode", "dynamicExpectedSources");
            payload.put("expectedSourceList", sourcePlan.isEmpty() ? null : sourcePlan.entrySet().stream()
                    .filter(entry -> isSourceEnabled(entry.getKey()) && !entry.getValue().isEmpty())
                    .map(Map.Entry::getKey).sorted().toList());
            payload.put("sourceActiveSymbols", sourceActiveSymbols);
            payload.put("updatedAt", now);

            redisTemplate.opsForValue().set(RedisKeys.SOURCE_HEALTH_GLOBAL, toJson(payload),
                    5, TimeUnit.MINUTES);
            if (globalCoverage == null) {
                redisTemplate.delete(RedisKeys.SOURCE_COVERAGE_GLOBAL);
            } else {
                redisTemplate.opsForValue().set(RedisKeys.SOURCE_COVERAGE_GLOBAL, globalCoverage.toPlainString(),
                        5, TimeUnit.MINUTES);
            }
            redisTemplate.opsForValue().set(RedisKeys.SOURCE_DEGRADED_SYMBOLS, String.valueOf(degradedSymbols),
                    5, TimeUnit.MINUTES);
        } catch (Exception e) {
            log.warn("Failed to update global source health: {}", e.getMessage());
        }
    }

    public BigDecimal coverageRatio(int available, int expected) {
        if (expected <= 0) {
            return BigDecimal.ZERO;
        }
        int safeAvailable = Math.max(0, Math.min(available, expected));
        return new BigDecimal(safeAvailable)
                .divide(new BigDecimal(expected), 4, RoundingMode.HALF_UP);
    }

    public boolean isCoverageHealthy(BigDecimal coverage) {
        if (coverage == null || minHealthyCoverage == null) {
            return false;
        }
        return coverage.add(COVERAGE_EPSILON).compareTo(minHealthyCoverage) >= 0;
    }

    // 计划切换与全局发布串行，避免旧计划的全局写回覆盖新身份。
    public synchronized void refreshExpectedSourceCoverageBaseline(List<String> okxSymbols, List<String> binanceSymbols,
            List<String> bybitSymbols) {
        Map<String, Set<String>> nextPlan = new LinkedHashMap<>();
        nextPlan.put("okx", Set.copyOf(buildExpectedStdSymbolSet("okx", okxSymbols)));
        if (binanceProperties.isEnabled()) {
            nextPlan.put("binance", Set.copyOf(buildExpectedStdSymbolSet("binance", binanceSymbols)));
        }
        if (bybitProperties.isEnabled()) {
            nextPlan.put("bybit", Set.copyOf(buildExpectedStdSymbolSet("bybit", bybitSymbols)));
        }
        expectedStdSymbolsBySource = Map.copyOf(nextPlan);
        updateGlobalSourceHealth(System.currentTimeMillis());
    }

    public Set<String> expectedSourceSetForSymbol(String stdSymbol) {
        return expectedSourceSetForSymbol(stdSymbol, expectedStdSymbolsBySource);
    }

    private Set<String> expectedSourceSetForSymbol(String stdSymbol, Map<String, Set<String>> sourcePlan) {
        String normalized = BinanceEndpointManager.normalizeToStdSymbol(stdSymbol);
        Set<String> expectedSources = new LinkedHashSet<>();
        if (normalized != null && !normalized.isBlank()) {
            for (Map.Entry<String, Set<String>> entry : sourcePlan.entrySet()) {
                Set<String> symbols = entry.getValue();
                String source = entry.getKey();
                if ("binance".equals(source) && binanceEndpointManager.isSourceSuppressedForSymbol(normalized)) {
                    continue;
                }
                if (symbols != null && symbols.contains(normalized) && isSourceEnabled(source)) {
                    expectedSources.add(source);
                }
            }
        }
        if (!expectedSources.isEmpty() || !sourcePlan.isEmpty()) {
            return expectedSources;
        }

        // 基线尚未建立时，优先使用当前仍有心跳的已启用来源；若所有来源暂时没有心跳，
        // 再使用配置中启用的来源集合。不能把固定的 OKX 当成默认值，否则纯 Bybit/Binance
        // 部署会被永久判定为缺源。
        expectedSources.addAll(activeSourcesByHeartbeat());
        if (!expectedSources.isEmpty()) {
            return expectedSources;
        }
        for (String source : SOURCE_BASE_WEIGHTS.keySet()) {
            if (isSourceEnabled(source)) {
                expectedSources.add(source);
            }
        }
        return expectedSources;
    }

    public int expectedSourcesForSymbol(String stdSymbol) {
        return Math.max(1, expectedSourceSetForSymbol(stdSymbol).size());
    }

    /**
     * Two-parameter convenience overload that uses the configured
     * {@code sourceHealthStaleMs} threshold.
     */
    public boolean isSourceStale(String source, String symbol) {
        return isSourceStale(source, symbol, sourceHealthStaleMs);
    }

    /**
     * Checks whether a specific source / symbol pair is stale by comparing
     * the last-seen timestamp stored in Redis against the given threshold.
     */
    public boolean isSourceStale(String source, String sourceSymbol, long staleMs) {
        try {
            long now = System.currentTimeMillis();
            long symbolLastSeen = 0L;

            String normalizedSourceSymbol = sourceSymbol == null ? "" : sourceSymbol.trim();
            if (!normalizedSourceSymbol.isBlank()) {
                String stdSymbol = symbolMappingClient.mapStdSymbol(source, normalizedSourceSymbol);
                if (stdSymbol != null && !stdSymbol.isBlank()) {
                    symbolLastSeen = Math.max(symbolLastSeen, MonitoringUtils.toLong(redisTemplate.opsForValue()
                            .get(RedisKeys.buildSourceLastSeenKey(source, stdSymbol))));
                }
                symbolLastSeen = Math.max(symbolLastSeen, MonitoringUtils.toLong(redisTemplate.opsForValue()
                        .get(RedisKeys.buildSourceLastSeenKey(source, normalizedSourceSymbol))));
            }

            if (symbolLastSeen > 0L) {
                return (now - symbolLastSeen) > staleMs;
            }

            long globalLastSeen = MonitoringUtils.toLong(redisTemplate.opsForValue()
                    .get(RedisKeys.buildSourceLastSeenKey(source)));
            if (globalLastSeen <= 0L) {
                return false;
            }
            // 源已经有心跳但当前symbol没有独立心跳，视为该symbol stale。
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 全局缺失率与发布快照共用计划、年龄和平均值口径；无观测时未知。 */
    public Double currentMissingRate() {
        List<SymbolSourceHealth> observations = currentObservations(System.currentTimeMillis(), expectedStdSymbolsBySource);
        BigDecimal sum = observations.stream()
                .map(health -> coverageRatio(health.availableSources(), health.expectedSources()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal coverage = meanCoverage(sum, observations.size());
        return coverage == null ? null : BigDecimal.ONE.subtract(coverage).doubleValue();
    }

    private List<SymbolSourceHealth> currentObservations(long now, Map<String, Set<String>> sourcePlan) {
        return symbolHealthCache.values().stream()
                .filter(health -> health.expectedSources() > 0 && health.sourcePlan().equals(sourcePlan)
                        && now >= health.updatedAt() && now - health.updatedAt() <= sourceHealthStaleMs)
                .toList();
    }

    private BigDecimal meanCoverage(BigDecimal sum, int observations) {
        return observations == 0 ? null : sum.divide(BigDecimal.valueOf(observations), 4, RoundingMode.HALF_UP);
    }

    /**
     * Clears this process's cached health observations and subscription baseline.
     */
    public synchronized void clearCaches() {
        symbolHealthCache.clear();
        expectedStdSymbolsBySource = Map.of();
    }

    // ─── private helpers ─────────────────────────────────────────────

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
                std = BinanceEndpointManager.normalizeToStdSymbol(sourceSymbol);
            }
            if (std != null && !std.isBlank()) {
                result.add(std);
            }
        }
        return result;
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
        return expected;
    }

    private Set<String> activeSourcesByHeartbeat() {
        Set<String> active = new LinkedHashSet<>();
        long now = System.currentTimeMillis();
        for (String source : SOURCE_BASE_WEIGHTS.keySet()) {
            if (!isSourceEnabled(source)) {
                continue;
            }
            long lastSeen = MonitoringUtils.toLong(
                    redisTemplate.opsForValue().get(RedisKeys.buildSourceLastSeenKey(source)));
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

    private String toJson(Map<String, Object> payload) {
        try {
            return OBJECT_MAPPER.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize source health payload", ex);
        }
    }

    // ─── inner types ─────────────────────────────────────────────────

    public record SourceQuote(
            String source,
            BigDecimal price,
            BigDecimal dqScore,
            BigDecimal weight,
            BigDecimal trustFactor) {
    }

    private record SymbolSourceHealth(int expectedSources, int availableSources, Set<String> availableSourceSet,
            long updatedAt, Map<String, Set<String>> sourcePlan) {
        public SymbolSourceHealth {
            availableSourceSet = Set.copyOf(availableSourceSet);
            sourcePlan = Map.copyOf(sourcePlan);
        }
    }
}
