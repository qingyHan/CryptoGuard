package com.crypto.api.cognition.impl;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.service.MarketDataService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.OrderBookLevel;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderbookSourceImplTest {

    @Mock MarketDataService marketDataService;
    @Mock StringRedisTemplate stringRedisTemplate;
    @Mock ValueOperations<String, String> valueOps;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private OrderbookSourceImpl source;

    private static final long FRESHNESS_MS = 15_000L;
    private static final String KEY = "market:depth:binance:BTC-USDT";

    @BeforeEach
    void setUp() {
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOps);
        source = new OrderbookSourceImpl(marketDataService, stringRedisTemplate, objectMapper, FRESHNESS_MS);
    }

    private MarketEvent event() {
        return MarketEvent.builder().symbol("BTC-USDT").build();
    }

    private String freshDepthJson() throws Exception {
        DepthEvent depth = DepthEvent.builder()
                .symbol("BTC-USDT").sourceSymbol("BTCUSDT").exchange("binance")
                .eventTime(System.currentTimeMillis()).ingestTime(System.currentTimeMillis())
                .bids(List.of(new OrderBookLevel(new BigDecimal("60000.1"), new BigDecimal("1.5"))))
                .asks(List.of(new OrderBookLevel(new BigDecimal("60000.2"), new BigDecimal("0.8"))))
                .build();
        return objectMapper.writeValueAsString(depth);
    }

    @Test
    void returnsObservedDepth_whenFreshSnapshotPresent() throws Exception {
        when(valueOps.get(eq(KEY))).thenReturn(freshDepthJson());

        Map<String, Object> result = source.latestNear(event());

        assertThat(result.get("provenance")).isEqualTo("OBSERVED");
        assertThat(result.get("synthetic")).isEqualTo(false);
        assertThat(result.get("exchange")).isEqualTo("binance");
        assertThat(result).containsKey("asOf").containsKey("staleness");
        List<?> bids = (List<?>) result.get("bids");
        List<?> firstBid = (List<?>) bids.getFirst();
        assertThat(firstBid).hasSize(2);
        assertThat(firstBid.get(0)).isEqualTo(60000.1);
        assertThat(firstBid.get(1)).isEqualTo(1.5);
        // [P1-4] 真实盘口附带流动性指标
        Map<?, ?> liq = (Map<?, ?>) result.get("liquidity");
        assertThat(liq).isNotNull();
        assertThat((double) liq.get("spread")).isCloseTo(0.1, org.assertj.core.data.Offset.offset(1e-9)); // 60000.2-60000.1
        assertThat(liq.containsKey("relativeSpread")).isTrue();
        assertThat(liq.containsKey("imbalance1pct")).isTrue();
        assertThat(liq.containsKey("bidDepth1pct")).isTrue();
        assertThat(liq.containsKey("askDepth1pct")).isTrue();
        // 命中真实盘口时不应触碰行情服务
        org.mockito.Mockito.verifyNoInteractions(marketDataService);
    }

    @Test
    void fallsBackToSynthetic_whenSnapshotMissing() {
        when(valueOps.get(eq(KEY))).thenReturn(null);
        MarketDataDTO.PriceData price = new MarketDataDTO.PriceData();
        price.setPrice(new BigDecimal("60000"));
        when(marketDataService.getRealtimePrice("BTC-USDT")).thenReturn(price);

        Map<String, Object> result = source.latestNear(event());

        assertThat(result.get("provenance")).isEqualTo("SYNTHETIC");
        assertThat(result.get("synthetic")).isEqualTo(true);
        assertThat(result.get("bids")).isNotNull();
    }

    @Test
    void fallsBackToSynthetic_whenSnapshotStale() throws Exception {
        DepthEvent stale = DepthEvent.builder()
                .symbol("BTC-USDT").sourceSymbol("BTCUSDT").exchange("binance")
                .eventTime(System.currentTimeMillis() - (FRESHNESS_MS + 60_000L))
                .ingestTime(System.currentTimeMillis() - (FRESHNESS_MS + 60_000L))
                .bids(List.of(new OrderBookLevel(new BigDecimal("60000"), new BigDecimal("1"))))
                .asks(List.of(new OrderBookLevel(new BigDecimal("60001"), new BigDecimal("1"))))
                .build();
        when(valueOps.get(eq(KEY))).thenReturn(objectMapper.writeValueAsString(stale));
        MarketDataDTO.PriceData price = new MarketDataDTO.PriceData();
        price.setPrice(new BigDecimal("60000"));
        when(marketDataService.getRealtimePrice("BTC-USDT")).thenReturn(price);

        Map<String, Object> result = source.latestNear(event());

        assertThat(result.get("provenance")).isEqualTo("SYNTHETIC");
    }

    @Test
    void fallsBackToSynthetic_whenRedisThrows() {
        when(valueOps.get(any())).thenThrow(new RuntimeException("redis down"));
        MarketDataDTO.PriceData price = new MarketDataDTO.PriceData();
        price.setPrice(new BigDecimal("60000"));
        when(marketDataService.getRealtimePrice("BTC-USDT")).thenReturn(price);

        Map<String, Object> result = source.latestNear(event());

        assertThat(result.get("provenance")).isEqualTo("SYNTHETIC");
    }

    @Test
    void emptyForNullOrBlankSymbol() {
        assertThat(source.latestNear(null)).isEmpty();
        MarketEvent blank = MarketEvent.builder().symbol("  ").build();
        assertThat(source.latestNear(blank)).isEmpty();
    }
}
