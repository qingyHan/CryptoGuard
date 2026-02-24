package com.crypto.api.service;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

class BacktestServiceTest {

    @Test
    void eventDrivenBacktestShouldProduceEquityCurve() {
        BacktestService service = new BacktestService();
        List<KlineData> series = buildSeries(80);

        BacktestParams params = BacktestParams.builder()
                .initialCash(new BigDecimal("10000"))
                .feeRate(new BigDecimal("0.001"))
                .slippageBps(5)
                .positionSize(new BigDecimal("0.95"))
                .build();

        BacktestResult result = service.runMACDBacktestEventDriven(series, params);
        Assertions.assertNotNull(result);
        Assertions.assertFalse(result.getEquityCurve().isEmpty());
        Assertions.assertTrue(result.getTotalFees() >= 0.0);
    }

    private List<KlineData> buildSeries(int count) {
        List<KlineData> series = new ArrayList<>();
        LocalDateTime base = LocalDateTime.now().minusMinutes(count);
        BigDecimal price = new BigDecimal("100");

        for (int i = 0; i < count; i++) {
            BigDecimal open = price;
            BigDecimal close = price.add(new BigDecimal("0.5"));
            BigDecimal high = close.add(new BigDecimal("0.2"));
            BigDecimal low = open.subtract(new BigDecimal("0.2"));

            series.add(KlineData.builder()
                    .symbol("BTC-USDT")
                    .interval("1m")
                    .openTime(base.plusMinutes(i))
                    .closeTime(base.plusMinutes(i + 1))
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
