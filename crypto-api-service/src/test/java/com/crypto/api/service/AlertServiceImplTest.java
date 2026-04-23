package com.crypto.api.service;

import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.impl.AlertServiceImpl;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AlertServiceImplTest {

    @Mock
    private AlertRecordMapper alertRecordMapper;

    @InjectMocks
    private AlertServiceImpl alertService;

    @Test
    void saveAlertShouldReturnFalseWhenDuplicateKey() {
        AlertRecord alert = buildAlert("alert-dup-1");
        when(alertRecordMapper.insert(any(AlertRecord.class)))
                .thenThrow(new DuplicateKeyException("Duplicate entry"));

        boolean saved = alertService.saveAlert(alert);

        assertFalse(saved);
    }

    @Test
    void saveAlertShouldReturnTrueWhenInserted() {
        AlertRecord alert = buildAlert("alert-ok-1");
        when(alertRecordMapper.insert(any(AlertRecord.class))).thenReturn(1);

        boolean saved = alertService.saveAlert(alert);

        assertTrue(saved);
    }

    @Test
    void getArbitrageWorkbenchItemsShouldMapMainlineAlertMetadata() {
        AlertRecord alert = AlertRecord.builder()
                .alertId("alert-arb-1")
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY)
                .severity(AlertSeverity.HIGH)
                .symbol("BTC-USDT")
                .triggerTime(LocalDateTime.of(2026, 4, 20, 12, 0))
                .changePercent(BigDecimal.valueOf(0.82))
                .metadata(Map.of(
                        "minExchange", "OKX",
                        "minPrice", BigDecimal.valueOf(49890),
                        "maxExchange", "Binance",
                        "maxPrice", BigDecimal.valueOf(50300),
                        "spreadPct", BigDecimal.valueOf(0.82)))
                .build();
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(alert));

        List<Map<String, Object>> items = alertService.getArbitrageWorkbenchItems("BTC-USDT", "OKX", 0.30d, 24, 120);

        assertEquals(1, items.size());
        assertEquals("mainline_alert", items.getFirst().get("source_type"));
        assertEquals("OKX -> Binance", items.getFirst().get("route"));
        assertEquals(0.82d, (Double) items.getFirst().get("spread_pct"));
        assertNull(items.getFirst().get("duration_ms"));
        assertNull(items.getFirst().get("exchange_count"));
    }

    @Test
    void getAlertStatisticsShouldDefaultToUtcWindow() {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            when(alertRecordMapper.getAlertStatistics(any(), any(), any())).thenReturn(Map.of());

            alertService.getAlertStatistics(null, null);

            ArgumentCaptor<LocalDateTime> startCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
            ArgumentCaptor<LocalDateTime> endCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(alertRecordMapper).getAlertStatistics(startCaptor.capture(), endCaptor.capture(), any());

            LocalDateTime end = endCaptor.getValue();
            LocalDateTime start = startCaptor.getValue();
            assertTrue(Math.abs(Duration.between(DateTimeUtil.nowUtc(), end).getSeconds()) <= 3);
            assertEquals(24L, Duration.between(start, end).toHours());
        } finally {
            TimeZone.setDefault(original);
        }
    }

    private AlertRecord buildAlert(String alertId) {
        return AlertRecord.builder()
                .alertId(alertId)
                .alertType(AlertType.PRICE_SPIKE)
                .severity(AlertSeverity.HIGH)
                .symbol("BTC-USDT")
                .currentPrice(BigDecimal.valueOf(50000))
                .changePercent(BigDecimal.valueOf(1.2))
                .triggerTime(LocalDateTime.now())
                .message("unit test")
                .build();
    }
}
