package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StrategyParamOverrideTest {

    @Test
    void macdStrategyShouldHonorCustomWarmupParams() {
        MacdStrategy strategy = new MacdStrategy();
        List<KlineData> series = buildSeries(9);

        assertThrows(IllegalArgumentException.class, () -> strategy.run(series, baseParams()));
        assertDoesNotThrow(() -> strategy.run(series, paramsWith(Map.of(
                "fastPeriod", 3,
                "slowPeriod", 6,
                "signalPeriod", 3))));
    }

    @Test
    void rsiStrategyShouldHonorCustomPeriodParams() {
        RsiStrategy strategy = new RsiStrategy();
        List<KlineData> series = buildSeries(9);

        assertThrows(IllegalArgumentException.class, () -> strategy.run(series, baseParams()));
        assertDoesNotThrow(() -> strategy.run(series, paramsWith(Map.of(
                "rsiPeriod", 5,
                "oversoldThreshold", 25,
                "overboughtThreshold", 75))));
    }

    @Test
    void bollingerStrategyShouldHonorCustomPeriodParams() {
        BollingerStrategy strategy = new BollingerStrategy();
        List<KlineData> series = buildSeries(9);

        assertThrows(IllegalArgumentException.class, () -> strategy.run(series, baseParams()));
        assertDoesNotThrow(() -> strategy.run(series, paramsWith(Map.of(
                "bollingerPeriod", 5,
                "stdDevMultiplier", 1.5))));
    }

    @Test
    void kdjStrategyShouldHonorCustomPeriodParams() {
        KdjStrategy strategy = new KdjStrategy();
        List<KlineData> series = buildSeries(9);

        assertThrows(IllegalArgumentException.class, () -> strategy.run(series, baseParams()));
        assertDoesNotThrow(() -> strategy.run(series, paramsWith(Map.of(
                "kdjPeriod", 5,
                "oversoldThreshold", 15,
                "overboughtThreshold", 85))));
    }

    private BacktestParams baseParams() {
        return BacktestParams.builder()
                .symbol("BTC-USDT")
                .startTime(1_700_000_000_000L)
                .endTime(1_700_000_540_000L)
                .initialCash(new BigDecimal("10000"))
                .feeRate(new BigDecimal("0.001"))
                .slippageBps(5)
                .positionSize(new BigDecimal("0.95"))
                .build();
    }

    private BacktestParams paramsWith(Map<String, Object> strategyParams) {
        BacktestParams params = baseParams();
        params.setStrategyParams(strategyParams);
        return params;
    }

    private List<KlineData> buildSeries(int count) {
        List<KlineData> series = new ArrayList<>();
        LocalDateTime baseTime = LocalDateTime.of(2026, 4, 23, 0, 0);
        BigDecimal price = new BigDecimal("100");
        for (int i = 0; i < count; i++) {
            BigDecimal open = price;
            BigDecimal close = price.add(new BigDecimal("1.2"));
            BigDecimal high = close.add(new BigDecimal("0.4"));
            BigDecimal low = open.subtract(new BigDecimal("0.3"));
            series.add(KlineData.builder()
                    .symbol("BTC-USDT")
                    .interval("1m")
                    .openTime(baseTime.plusMinutes(i))
                    .closeTime(baseTime.plusMinutes(i + 1))
                    .open(open)
                    .close(close)
                    .high(high)
                    .low(low)
                    .volume(new BigDecimal("10"))
                    .quoteVolume(new BigDecimal("1000"))
                    .trades(10)
                    .build());
            price = close;
        }
        return series;
    }
}
