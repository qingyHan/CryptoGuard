package com.crypto.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.impl.AlertServiceImpl;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertLifecycleStatus;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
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

    @BeforeEach
    void setUpTableInfo() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), "AlertServiceImplTest"),
                AlertRecordPO.class);
    }

    @Test
    void saveAlertShouldReturnFalseWhenDuplicateKey() {
        AlertRecord alert = buildAlert("alert-dup-1");
        when(alertRecordMapper.insert(any(AlertRecordPO.class)))
                .thenThrow(new DuplicateKeyException("Duplicate entry"));

        boolean saved = alertService.saveAlert(alert);

        assertFalse(saved);
    }

    @Test
    void saveAlertShouldReturnTrueWhenInserted() {
        AlertRecord alert = buildAlert("alert-ok-1");
        when(alertRecordMapper.insert(any(AlertRecordPO.class))).thenReturn(1);

        boolean saved = alertService.saveAlert(alert);

        assertTrue(saved);
        ArgumentCaptor<AlertRecordPO> captor = ArgumentCaptor.forClass(AlertRecordPO.class);
        verify(alertRecordMapper).insert(captor.capture());
        assertEquals(AlertLifecycleStatus.OPEN, captor.getValue().getLifecycleStatus());
        assertEquals(1, captor.getValue().getDedupCount());
        assertTrue(captor.getValue().getFingerprint() != null && captor.getValue().getFingerprint().length() == 64);
    }

    @Test
    void ingestAlertShouldDeduplicateActiveFingerprintWithoutNotify() {
        AlertRecordPO active = AlertRecordPO.fromDTO(buildAlert("alert-active"));
        active.setId(7L);
        active.setTenantId(1L);
        active.setLifecycleStatus(AlertLifecycleStatus.OPEN);
        active.setFingerprint("fingerprint-1");
        active.setDedupCount(2);
        active.setFirstSeenAt(LocalDateTime.of(2026, 4, 20, 12, 0));
        active.setLastSeenAt(LocalDateTime.of(2026, 4, 20, 12, 1));

        AlertRecord incoming = buildAlert("alert-incoming");
        incoming.setFingerprint("fingerprint-1");
        incoming.setTriggerTime(LocalDateTime.of(2026, 4, 20, 12, 2));
        when(alertRecordMapper.selectOne(any())).thenReturn(active);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        AlertIngestionResult result = alertService.ingestAlert(incoming);

        assertEquals(AlertIngestionResult.Status.DEDUPED, result.status());
        assertFalse(result.shouldNotify());
        assertEquals(7L, incoming.getId());
        assertEquals(3, incoming.getDedupCount());
        assertEquals("suppressed", incoming.getRoutingChannel());
        ArgumentCaptor<LambdaUpdateWrapper<AlertRecordPO>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(alertRecordMapper).update(any(), updateCaptor.capture());
        assertTrue(updateCaptor.getValue().getSqlSet()
                .contains("typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler"));
    }

    @Test
    void ingestAlertShouldNotifyWhenSeverityEscalates() {
        AlertRecordPO active = AlertRecordPO.fromDTO(buildAlert("alert-active"));
        active.setId(8L);
        active.setTenantId(1L);
        active.setLifecycleStatus(AlertLifecycleStatus.ACKED);
        active.setFingerprint("fingerprint-2");
        active.setSeverity(AlertSeverity.MEDIUM);
        active.setDedupCount(1);

        AlertRecord incoming = buildAlert("alert-escalated");
        incoming.setFingerprint("fingerprint-2");
        incoming.setSeverity(AlertSeverity.CRITICAL);
        when(alertRecordMapper.selectOne(any())).thenReturn(active);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        AlertIngestionResult result = alertService.ingestAlert(incoming);

        assertEquals(AlertIngestionResult.Status.ESCALATED, result.status());
        assertTrue(result.shouldNotify());
        assertEquals(AlertLifecycleStatus.OPEN, incoming.getLifecycleStatus());
        assertEquals("priority", incoming.getRoutingChannel());
    }

    @Test
    void resolveAlertShouldCloseLifecycleAndMarkRead() {
        AlertRecordPO active = AlertRecordPO.fromDTO(buildAlert("alert-resolve"));
        active.setId(9L);
        active.setTenantId(1L);
        active.setLifecycleStatus(AlertLifecycleStatus.OPEN);
        when(alertRecordMapper.selectById(9L)).thenReturn(active);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        boolean resolved = alertService.resolveAlert(9L);

        assertTrue(resolved);
        verify(alertRecordMapper).update(any(), any());
    }

    @Test
    void updateAlertExplanationShouldUseJsonTypeHandlerForMetadata() {
        AlertRecordPO active = AlertRecordPO.fromDTO(buildAlert("alert-explain"));
        active.setId(10L);
        active.setMetadata(Map.of("score", 95));
        when(alertRecordMapper.selectById(10L)).thenReturn(active);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        alertService.updateAlertExplanation(10L, "explanation text");

        ArgumentCaptor<LambdaUpdateWrapper<AlertRecordPO>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(alertRecordMapper).update(any(), updateCaptor.capture());
        String sqlSet = updateCaptor.getValue().getSqlSet();
        assertTrue(sqlSet.contains("metadata"));
        assertTrue(sqlSet.contains("typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler"));
    }

    @Test
    void getArbitrageWorkbenchItemsShouldMapMainlineAlertMetadata() {
        AlertRecordPO alertPO = AlertRecordPO.fromDTO(AlertRecord.builder()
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
                .build());
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(alertPO));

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
