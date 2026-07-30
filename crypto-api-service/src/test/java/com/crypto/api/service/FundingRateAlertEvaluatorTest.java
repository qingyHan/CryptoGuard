package com.crypto.api.service;

import com.crypto.api.config.FundingRateProperties;
import com.crypto.api.dto.FundingRateSnapshot;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FundingRateAlertEvaluatorTest {

    private final FundingRateAlertEvaluator evaluator =
            new FundingRateAlertEvaluator(new FundingRateProperties());

    @Test
    void 正常费率和基差不应产生告警() {
        assertThat(evaluator.evaluate(null, snapshot("0.0001", "0.001"))).isEmpty();
    }

    @Test
    void 符号翻转和基差越限应生成两个可追溯告警() {
        FundingRateSnapshot previous = snapshot("-0.0002", "0.001");
        FundingRateSnapshot current = snapshot("0.0006", "0.006");

        List<AlertRecord> alerts = evaluator.evaluate(previous, current);

        assertThat(alerts).extracting(AlertRecord::getAlertType)
                .containsExactly(AlertType.FUNDING_RATE_ANOMALY, AlertType.BASIS_ANOMALY);
        assertThat(alerts).allMatch(alert -> alert.getSeverity() == AlertSeverity.HIGH);
        assertThat(alerts.get(0).getMetadata().toString()).contains("SIGN_FLIP", "EXTREME_RATE", "OBSERVED");
    }

    @Test
    void 严重阈值应提升等级且重放生成相同ID() {
        FundingRateSnapshot current = snapshot("0.0012", "-0.012");

        List<AlertRecord> first = evaluator.evaluate(null, current);
        List<AlertRecord> replay = evaluator.evaluate(null, current);

        assertThat(first).allMatch(alert -> alert.getSeverity() == AlertSeverity.CRITICAL);
        assertThat(first).extracting(AlertRecord::getAlertId)
                .containsExactlyElementsOf(replay.stream().map(AlertRecord::getAlertId).toList());
    }

    @Test
    void 前值接近零的符号变化不应误报为费率翻转() {
        FundingRateSnapshot previous = snapshot("-0.00001", "0.001");
        FundingRateSnapshot current = snapshot("0.0002", "0.001");

        assertThat(evaluator.evaluate(previous, current)).isEmpty();
    }

    static FundingRateSnapshot snapshot(String fundingRate, String basisRate) {
        LocalDateTime time = LocalDateTime.of(2026, 7, 30, 8, 0);
        BigDecimal index = new BigDecimal("60000");
        BigDecimal rate = new BigDecimal(basisRate);
        BigDecimal basis = index.multiply(rate);
        return new FundingRateSnapshot(
                "binance", "BTC-USDT", "BTCUSDT", time, time.plusMinutes(1), 8,
                new BigDecimal(fundingRate), new BigDecimal(fundingRate).multiply(BigDecimal.valueOf(1095)),
                index.add(basis), index, basis, rate, time.plusHours(7),
                "binance-fapi/premiumIndex", time.plusMinutes(1));
    }
}
