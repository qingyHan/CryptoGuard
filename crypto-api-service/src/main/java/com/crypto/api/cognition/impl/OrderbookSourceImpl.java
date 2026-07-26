package com.crypto.api.cognition.impl;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.service.MarketDataService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.OrderbookSource;
import com.crypto.common.analytics.OrderBookAnalytics;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.OrderBookLevel;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.*;

/**
 * 盘口深度快照数据源（SPI 实现）。
 * <p>
 * <b>优先返回真实盘口</b>：从 Redis 读取 {@link com.crypto.common.entity.DepthEvent} 快照
 * （由 collector 的 DepthCollectorService 通过 Binance 部分深度推流写入，key 见
 * {@link RedisKeys#buildDepthSnapshotKey}）。命中且新鲜则 {@code provenance=OBSERVED}。
 * </p>
 * <p>
 * <b>优雅降级</b>：未启用 depth 采集 / 快照缺失 / 已过期（超 {@code freshnessMs}）时，
 * 回落到以实时融合成交价为中心的<u>合成</u> 10 档盘口，并明确标注 {@code synthetic=true}、
 * {@code provenance=SYNTHETIC}，证据图与叙事层据此如实披露其为模拟数据，绝不冒充观测。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Service
public class OrderbookSourceImpl implements OrderbookSource {

    /** 真实快照优先尝试的交易所顺序（与 DepthCollectorService 写入的 exchange 对齐）。 */
    private static final List<String> PREFERRED_EXCHANGES = List.of("binance");

    /** 流动性指标统计的中间价 ±1% 区间。 */
    private static final BigDecimal ONE_PCT = new BigDecimal("0.01");

    private final MarketDataService marketDataService;
    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final long freshnessMs;
    private final Random random = new Random();

    public OrderbookSourceImpl(MarketDataService marketDataService,
                               StringRedisTemplate stringRedisTemplate,
                               ObjectMapper objectMapper,
                               @Value("${crypto.cognition.orderbook.freshness-ms:15000}") long freshnessMs) {
        this.marketDataService = marketDataService;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.freshnessMs = freshnessMs;
    }

    @Override
    public Map<String, Object> latestNear(MarketEvent trigger) {
        if (trigger == null) {
            log.warn("盘口深度快照抓取拦截：触发事件(MarketEvent)为 null");
            return Collections.emptyMap();
        }
        String symbol = trigger.getSymbol();
        if (symbol == null || symbol.isBlank()) {
            log.warn("盘口深度快照抓取拦截：交易对无效");
            return Collections.emptyMap();
        }

        // 1. 优先真实盘口
        Map<String, Object> real = tryRealDepth(symbol);
        if (real != null) {
            return real;
        }

        // 2. 降级合成盘口（明确标注）
        return syntheticDepth(symbol);
    }

    // ── 真实盘口 ────────────────────────────────────────────────────────────────

    private Map<String, Object> tryRealDepth(String symbol) {
        for (String exchange : PREFERRED_EXCHANGES) {
            try {
                String key = RedisKeys.buildDepthSnapshotKey(exchange, symbol);
                String json = stringRedisTemplate.opsForValue().get(key);
                if (json == null || json.isBlank()) {
                    continue;
                }
                DepthEvent depth = objectMapper.readValue(json, DepthEvent.class);
                if (depth == null || !depth.isValid()) {
                    continue;
                }
                long asOf = depth.getEventTime() != null ? depth.getEventTime() : 0L;
                long staleness = System.currentTimeMillis() - asOf;
                if (asOf <= 0 || staleness > freshnessMs) {
                    log.debug("交易对 [{}] 真实盘口已过期（staleness={}ms > {}ms），降级合成",
                            symbol, staleness, freshnessMs);
                    continue;
                }

                Map<String, Object> map = new HashMap<>();
                map.put("bids", toPairs(depth.getBids()));
                map.put("asks", toPairs(depth.getAsks()));
                BigDecimal mid = depth.midPrice();
                map.put("basePrice", mid != null ? mid.doubleValue() : null);
                map.put("symbol", symbol);
                map.put("exchange", exchange);
                map.put("timestamp", asOf);
                map.put("asOf", asOf);
                map.put("staleness", Math.max(0, staleness));
                map.put("synthetic", false);
                map.put("provenance", "OBSERVED");
                // [P1-4] 真实盘口才有意义的微观结构指标，供证据图/叙事引用真实流动性
                map.put("liquidity", liquidityMetrics(depth));
                log.debug("交易对 [{}] 命中真实盘口快照（{}，staleness={}ms）", symbol, exchange, staleness);
                return map;
            } catch (Exception e) {
                log.warn("读取交易对 [{}] 真实盘口快照失败（{}），尝试下一来源/降级：reason={}",
                        symbol, exchange, e.getClass().getSimpleName());
            }
        }
        return null;
    }

    /** 基于真实盘口计算微观结构指标（仅真实快照可信，合成盘口不产出）。 */
    private Map<String, Object> liquidityMetrics(DepthEvent depth) {
        Map<String, Object> m = new HashMap<>();
        BigDecimal spread = OrderBookAnalytics.spread(depth);
        BigDecimal relSpread = OrderBookAnalytics.relativeSpread(depth);
        BigDecimal imbalance = OrderBookAnalytics.imbalance(depth, ONE_PCT);
        BigDecimal bidDepth1pct = OrderBookAnalytics.depthWithin(depth, OrderBookAnalytics.Side.SELL, ONE_PCT);
        BigDecimal askDepth1pct = OrderBookAnalytics.depthWithin(depth, OrderBookAnalytics.Side.BUY, ONE_PCT);
        if (spread != null) m.put("spread", spread.doubleValue());
        if (relSpread != null) m.put("relativeSpread", relSpread.doubleValue());
        if (imbalance != null) m.put("imbalance1pct", imbalance.doubleValue());
        m.put("bidDepth1pct", bidDepth1pct.doubleValue());
        m.put("askDepth1pct", askDepth1pct.doubleValue());
        return m;
    }

    /** OrderBookLevel 列表 → [[price, qty], ...]（保持交易所原序：bids 降序、asks 升序）。 */
    private List<List<Double>> toPairs(List<OrderBookLevel> levels) {
        List<List<Double>> pairs = new ArrayList<>();
        if (levels == null) {
            return pairs;
        }
        for (OrderBookLevel lv : levels) {
            if (lv == null || lv.getPrice() == null || lv.getQuantity() == null) {
                continue;
            }
            pairs.add(List.of(lv.getPrice().doubleValue(), lv.getQuantity().doubleValue()));
        }
        return pairs;
    }

    // ── 降级合成盘口（明确标注 SYNTHETIC）─────────────────────────────────────────

    private Map<String, Object> syntheticDepth(String symbol) {
        log.debug("交易对 [{}] 无可用真实盘口，生成【合成】快照（非真实挂单簿）", symbol);
        try {
            MarketDataDTO.PriceData priceData = marketDataService.getRealtimePrice(symbol);
            BigDecimal basePrice;
            if (priceData != null && priceData.getPrice() != null
                    && priceData.getPrice().compareTo(BigDecimal.ZERO) > 0) {
                basePrice = priceData.getPrice();
            } else {
                log.warn("未能获取交易对 [{}] 实时融合成交价，使用兜底值 100.00", symbol);
                basePrice = new BigDecimal("100.00");
            }

            List<List<Double>> bids = new ArrayList<>();
            List<List<Double>> asks = new ArrayList<>();
            double baseVal = basePrice.doubleValue();
            for (int i = 1; i <= 10; i++) {
                double bidPrice = round(baseVal * (1.0 - 0.0005 * i), 6);
                double askPrice = round(baseVal * (1.0 + 0.0005 * i), 6);
                double bidQty = round((11 - i) * (0.5 + random.nextDouble() * 1.5), 4);
                double askQty = round((11 - i) * (0.5 + random.nextDouble() * 1.5), 4);
                bids.add(List.of(bidPrice, bidQty));
                asks.add(List.of(askPrice, askQty));
            }
            bids.sort((o1, o2) -> Double.compare(o2.get(0), o1.get(0)));
            asks.sort((o1, o2) -> Double.compare(o1.get(0), o2.get(0)));

            Map<String, Object> depthMap = new HashMap<>();
            depthMap.put("bids", bids);
            depthMap.put("asks", asks);
            depthMap.put("basePrice", round(baseVal, 6));
            depthMap.put("symbol", symbol);
            depthMap.put("timestamp", Instant.now().toEpochMilli());
            depthMap.put("synthetic", true);
            depthMap.put("provenance", "SYNTHETIC");
            return depthMap;
        } catch (Exception e) {
            log.error("生成交易对 [{}] 合成盘口快照异常：reason={}",
                    symbol, e.getClass().getSimpleName());
            return Collections.emptyMap();
        }
    }

    private double round(double value, int places) {
        if (places < 0) throw new IllegalArgumentException();
        return BigDecimal.valueOf(value).setScale(places, RoundingMode.HALF_UP).doubleValue();
    }
}
