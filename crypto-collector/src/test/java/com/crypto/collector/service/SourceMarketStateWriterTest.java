package com.crypto.collector.service;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.market.MarketQuotePolicy;
import com.crypto.common.utils.JsonUtil;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import java.math.BigDecimal;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SourceMarketStateWriterTest {
    private static RedisScript<Long> anyLongScript() {
        return any();
    }

    @Test
    void portableProjectionCarriesOneAbsoluteDeadlineAndFailuresPropagate() {
        var redis = mock(StringRedisTemplate.class);
        var registry = new SimpleMeterRegistry();
        var writer = new SourceMarketStateWriter(redis, new MarketQuotePolicy(120_000, 10_000), registry);
        long time = System.currentTimeMillis() - 1_000;
        var event = TradeEvent.builder().sourceExchange("okx").sourceSymbol("BTC-USDT")
                .symbol("BTC-USDT").eventTime(time).tradeTime(time).tradeId(1L)
                .price(new BigDecimal("100")).quantity(BigDecimal.ONE).dqScore(new BigDecimal("0.95")).build();
        List<String> keys = List.of("market:source:okx:BTC-USDT", "market:price:okx:BTC-USDT",
                "market:dq:okx:BTC-USDT", "monitor:source:last_seen:okx:BTC-USDT", "monitor:source:last_seen:okx");
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        when(redis.execute(anyLongScript(), anyList(), any(Object[].class))).thenReturn(1L);
        assertEquals(SourceMarketStateWriter.Result.UPDATED, writer.write(event));
        verify(redis).execute(anyLongScript(), eq(keys), eq("1"), eq(String.valueOf(time)),
                eq(String.valueOf(time + 120_000)), payload.capture(), eq("100"), eq("0.95"), eq("300000"));
        var state = JsonUtil.fromJsonToMap(payload.getValue());
        assertEquals("BTC-USDT", state.get("symbol"));
        assertEquals("okx", state.get("source"));
        assertEquals(0, new BigDecimal("100").compareTo(new BigDecimal(state.get("price").toString())));
        assertEquals(0, new BigDecimal("0.95").compareTo(new BigDecimal(state.get("dqScore").toString())));
        assertEquals(time + 120_000, ((Number) state.get("validUntil")).longValue());
        when(redis.execute(anyLongScript(), anyList(), any(Object[].class)))
                .thenThrow(new IllegalStateException("unavailable"));
        assertThrows(IllegalStateException.class, () -> writer.write(event));
        assertEquals(1, registry.get("collector.source.quote.write").tag("result", "ERROR").counter().count());
    }
}
