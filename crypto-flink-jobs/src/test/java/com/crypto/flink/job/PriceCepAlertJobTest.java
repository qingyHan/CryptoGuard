package com.crypto.flink.job;

import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.KlineData;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import org.apache.flink.cep.PatternSelectFunction;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PriceCepAlertJobTest {

    @Test
    void testBreakoutSelectFunction_risingPattern() throws Exception {
        PatternSelectFunction<KlineData, AlertRecord> selectFn = PriceCepAlertJob.buildBreakoutSelectFunction(2.0);

        KlineData k1 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("100"))
                .close(new BigDecimal("101"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 0))
                .build();
        KlineData k2 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("101"))
                .close(new BigDecimal("102"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 1))
                .build();
        KlineData k3 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("102"))
                .close(new BigDecimal("103"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 2))
                .build();

        Map<String, List<KlineData>> patternMap = new HashMap<>();
        patternMap.put("seq", Arrays.asList(k1, k2, k3));

        AlertRecord alert = selectFn.select(patternMap);
        assertNotNull(alert);
        assertEquals("BTC_USDT", alert.getSymbol());
        assertEquals(AlertType.PRICE_SPIKE, alert.getAlertType());
        // changePct = (103 - 100) / 100 * 100 = 3.0%
        assertEquals(new BigDecimal("3.00"), alert.getChangePercent());
        assertEquals(AlertSeverity.MEDIUM, alert.getSeverity()); // changePercent=3% -> Medium
        assertTrue(alert.getMessage().contains("突破上涨"));
    }

    @Test
    void testBreakoutSelectFunction_fallingPattern() throws Exception {
        PatternSelectFunction<KlineData, AlertRecord> selectFn = PriceCepAlertJob.buildBreakoutSelectFunction(2.0);

        KlineData k1 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("100"))
                .close(new BigDecimal("99"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 0))
                .build();
        KlineData k2 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("99"))
                .close(new BigDecimal("98"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 1))
                .build();
        KlineData k3 = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("98"))
                .close(new BigDecimal("97"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 2))
                .build();

        Map<String, List<KlineData>> patternMap = new HashMap<>();
        patternMap.put("seq", Arrays.asList(k1, k2, k3));

        AlertRecord alert = selectFn.select(patternMap);
        assertNotNull(alert);
        assertEquals("BTC_USDT", alert.getSymbol());
        assertEquals(AlertType.PRICE_DROP, alert.getAlertType());
        // changePct = (97 - 100) / 100 * 100 = -3.0%
        assertEquals(new BigDecimal("-3.00"), alert.getChangePercent());
        assertTrue(alert.getMessage().contains("持续下跌"));
    }

    @Test
    void testVolatilitySelectFunction() throws Exception {
        PatternSelectFunction<KlineData, AlertRecord> selectFn = PriceCepAlertJob.buildVolatilitySelectFunction();

        KlineData k = KlineData.builder()
                .symbol("BTC_USDT")
                .open(new BigDecimal("100"))
                .high(new BigDecimal("104"))
                .low(new BigDecimal("100"))
                .close(new BigDecimal("103"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 0))
                .build();

        Map<String, List<KlineData>> patternMap = new HashMap<>();
        patternMap.put("spike", Arrays.asList(k));

        AlertRecord alert = selectFn.select(patternMap);
        assertNotNull(alert);
        assertEquals("BTC_USDT", alert.getSymbol());
        assertEquals(AlertType.VOLATILITY_ANOMALY, alert.getAlertType());
        // amplitude = (104 - 100) / 100 * 100 = 4.0%
        assertEquals(new BigDecimal("4.00"), alert.getChangePercent());
        assertEquals(AlertSeverity.HIGH, alert.getSeverity()); // amplitude = 4% -> amplitude >= 5 is CRITICAL, else HIGH
    }

    @Test
    void testVolumeSelectFunction() throws Exception {
        PatternSelectFunction<KlineData, AlertRecord> selectFn = PriceCepAlertJob.buildVolumeSelectFunction(3.0);

        KlineData prev = KlineData.builder()
                .symbol("BTC_USDT")
                .volume(new BigDecimal("100"))
                .build();
        KlineData current = KlineData.builder()
                .symbol("BTC_USDT")
                .volume(new BigDecimal("350"))
                .close(new BigDecimal("50000"))
                .closeTime(LocalDateTime.of(2026, 5, 21, 10, 0))
                .build();

        Map<String, List<KlineData>> patternMap = new HashMap<>();
        patternMap.put("prev", Arrays.asList(prev));
        patternMap.put("current", Arrays.asList(current));

        AlertRecord alert = selectFn.select(patternMap);
        assertNotNull(alert);
        assertEquals("BTC_USDT", alert.getSymbol());
        assertEquals(AlertType.VOLUME_ANOMALY, alert.getAlertType());
        // ratio = 350 / 100 = 3.5
        assertEquals(new BigDecimal("3.50"), alert.getChangePercent());
        assertEquals(AlertSeverity.HIGH, alert.getSeverity()); // ratio = 3.5 -> ratio >= 5 is CRITICAL, else HIGH
    }
}
