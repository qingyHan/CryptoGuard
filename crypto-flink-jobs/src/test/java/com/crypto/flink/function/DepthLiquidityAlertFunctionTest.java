package com.crypto.flink.function;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.flink.model.DepthLiquidityMetrics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DepthLiquidityAlertFunctionTest {

    private DepthLiquidityAlertFunction function;

    @BeforeEach
    void setUp() {
        function = DepthLiquidityAlertFunction.create(
                decimal("0.65"), decimal("0.85"),
                decimal("0.003"), decimal("0.01"),
                decimal("0.50"), decimal("0.75"), 5L);
    }

    @Test
    void 未越限指标不应产生告警() {
        assertNull(function.createAlert(metrics("0.2", "0.001", "0.1")));
    }

    @Test
    void 稀疏窗口即使越限也不应产生告警() {
        DepthLiquidityMetrics sparse = metrics("0.9", "0.02", "0.9");
        sparse.setSampleCount(4L);

        assertNull(function.createAlert(sparse));
    }

    @Test
    void 警告阈值应产生高等级聚合告警() {
        AlertRecord alert = function.createAlert(metrics("0.7", "0.004", "0.1"));

        assertEquals(AlertType.MARKET_DEPTH_IMBALANCE, alert.getAlertType());
        assertEquals(AlertSeverity.HIGH, alert.getSeverity());
        assertEquals("realtime", alert.getRoutingChannel());
        assertTrue(alert.getMetadata().toString().contains("IMBALANCE"));
        assertTrue(alert.getMetadata().toString().contains("WIDE_SPREAD"));
    }

    @Test
    void 任一严重阈值越限应提升为严重等级且ID确定() {
        DepthLiquidityMetrics metrics = metrics("0.2", "0.02", "0.8");

        AlertRecord first = function.createAlert(metrics);
        AlertRecord replay = function.createAlert(metrics);

        assertEquals(AlertSeverity.CRITICAL, first.getSeverity());
        assertEquals("priority", first.getRoutingChannel());
        assertEquals(first.getAlertId(), replay.getAlertId());
    }

    private static DepthLiquidityMetrics metrics(String imbalance, String spread, String drop) {
        return DepthLiquidityMetrics.builder()
                .exchange("binance")
                .stdSymbol("BTC-USDT")
                .windowStart(1_700_000_000_000L)
                .windowEnd(1_700_000_060_000L)
                .avgImbalance(decimal(imbalance))
                .avgRelativeSpread(decimal(spread))
                .maxAbsImbalance(decimal(imbalance))
                .maxRelativeSpread(decimal(spread))
                .depthDropRatio(decimal(drop))
                .avgBidDepthBaseQty(decimal("5"))
                .avgAskDepthBaseQty(decimal("5"))
                .latestMidPrice(decimal("100"))
                .sampleCount(10L)
                .build();
    }

    private static BigDecimal decimal(String value) {
        return new BigDecimal(value);
    }
}
