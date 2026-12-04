package com.crypto.flink.function;

import com.crypto.common.entity.TradeEvent;
import org.apache.flink.api.common.eventtime.Watermark;
import org.apache.flink.api.common.eventtime.WatermarkGeneratorSupplier;
import org.apache.flink.api.common.eventtime.WatermarkOutput;
import org.apache.flink.util.clock.SystemClock;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KlineTradeWatermarksTest {

    @Test
    void invalidTradesDoNotAdvanceWatermarksAndFutureTradesKeepTheirOriginalTimestamp() {
        long now = Instant.parse("2026-12-04T10:00:31Z").toEpochMilli();
        Duration disorder = Duration.ofSeconds(5);
        var strategy = new KlineTradeWatermarks(disorder, Duration.ofSeconds(30),
                Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC));
        var context = mock(WatermarkGeneratorSupplier.Context.class);
        when(context.getInputActivityClock()).thenReturn(SystemClock.getInstance());
        var generator = strategy.createWatermarkGenerator(context);
        var output = mock(WatermarkOutput.class);
        long regularTimestamp = now - 4_000;
        var regular = trade(regularTimestamp, BigDecimal.ONE);
        generator.onEvent(regular, regularTimestamp, output);
        generator.onPeriodicEmit(output);

        long futureTimestamp = now + 40_000;
        generator.onEvent(trade(futureTimestamp, BigDecimal.ZERO), futureTimestamp, output);
        generator.onPeriodicEmit(output);
        verify(output, times(2)).emitWatermark(new Watermark(regularTimestamp - disorder.toMillis() - 1));

        var future = trade(futureTimestamp, BigDecimal.ONE);
        long assigned = strategy.createTimestampAssigner(null).extractTimestamp(future, 0);
        assertEquals(futureTimestamp, assigned);
        generator.onEvent(future, assigned, output);
        generator.onPeriodicEmit(output);
        verify(output).emitWatermark(new Watermark(now - disorder.toMillis() - 1));
    }

    private static TradeEvent trade(long timestamp, BigDecimal price) {
        return TradeEvent.builder().sourceExchange("binance").sourceSymbol("BTCUSDT").symbol("BTC-USDT")
                .eventTime(timestamp).tradeTime(timestamp).quantity(BigDecimal.ONE).price(price).build();
    }
}
