package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RealizedVolatilityThresholdsTest {

    @Test
    void adaptiveThresholdShouldTightenInQuietMarketAndWidenInHighVolMarket() {
        double staticThreshold = 2.0;

        double quietThreshold = RealizedVolatilityThresholds.adaptiveThresholdPct(staticThreshold, 0.10, true);
        double highVolThreshold = RealizedVolatilityThresholds.adaptiveThresholdPct(staticThreshold, 4.00, true);

        assertTrue(quietThreshold < staticThreshold);
        assertTrue(highVolThreshold > staticThreshold);
    }

    @Test
    void adaptiveThresholdShouldFallbackToStaticWhenDisabled() {
        assertEquals(2.0, RealizedVolatilityThresholds.adaptiveThresholdPct(2.0, 4.00, false));
    }

    @Test
    void realizedVolatilityShouldUseRollingCloseReturns() {
        LocalDateTime base = LocalDateTime.of(2026, 6, 13, 10, 0);
        List<KlineData> klines = List.of(
                kline("100.00", base),
                kline("101.00", base.plusMinutes(1)),
                kline("99.00", base.plusMinutes(2)),
                kline("102.00", base.plusMinutes(3))
        );

        double realizedVolPct = RealizedVolatilityThresholds.realizedVolatilityPct(klines);

        assertTrue(realizedVolPct > 3.0);
    }

    private KlineData kline(String close, LocalDateTime closeTime) {
        return KlineData.builder()
                .symbol("BTC-USDT")
                .open(new BigDecimal(close))
                .close(new BigDecimal(close))
                .closeTime(closeTime)
                .build();
    }
}
