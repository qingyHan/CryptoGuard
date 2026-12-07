package com.crypto.api.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.crypto.api.config.GlobalExceptionHandler;
import com.crypto.api.controller.AlertController;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.security.AuthContext;
import com.crypto.api.service.impl.AlertServiceImpl;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertLifecycleStatus;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.crypto.api.testsupport.MockitoGenericSupport.lambdaUpdateWrapperCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@Isolated
class AlertServiceImplTest {

    @Test
    void invertedAlertRangeReturnsThePublicBadRequestBeforeReadingStorage() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new AlertController(alertService))
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        mvc.perform(get("/api/alerts")
                        .param("startTime", "2026-06-19T12:00:00")
                        .param("endTime", "2026-06-19T11:00:00"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(alertRecordMapper);
    }

    @Test
    void deduplicationIdentityIsIndependentOfTheJvmLanguage() {
        Locale previous = Locale.getDefault();
        Locale display = Locale.getDefault(Locale.Category.DISPLAY);
        Locale format = Locale.getDefault(Locale.Category.FORMAT);
        try {
            AlertRecord english = buildAlert("locale-en");
            english.setSymbol("link-usdt");
            english.setSourceExchange("BINANCE");
            Locale.setDefault(Locale.US);
            alertService.ingestAlert(english);

            AlertRecord turkish = buildAlert("locale-tr");
            turkish.setSymbol("link-usdt");
            turkish.setSourceExchange("BINANCE");
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            alertService.ingestAlert(turkish);

            assertNotNull(english.getFingerprint());
            assertEquals(english.getFingerprint(), turkish.getFingerprint());
        } finally {
            Locale.setDefault(previous);
            Locale.setDefault(Locale.Category.DISPLAY, display);
            Locale.setDefault(Locale.Category.FORMAT, format);
        }
    }

    @Mock
    private AlertRecordMapper alertRecordMapper;

    @Mock
    private AlertBriefService alertBriefService;

    @Mock
    private AlertCaseIndexService alertCaseIndexService;

    @Mock
    private com.crypto.api.repository.AlertIngestionReceiptMapper receiptMapper;

    @Mock
    private AlertNotificationRoutingService notificationRoutingService;

    @InjectMocks
    private AlertServiceImpl alertService;

    @AfterEach
    void clearPrincipal() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAlertUser(String role) {
        var authentication = new UsernamePasswordAuthenticationToken("alert-user", null, List.of());
        authentication.setDetails(AuthContext.builder().userId(7L).tenantId(1L).roles(List.of(role)).build());
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @BeforeEach
    void setUpTableInfo() {
        org.mockito.Mockito.lenient().when(receiptMapper.claim(any())).thenReturn(1);
        org.mockito.Mockito.lenient().when(alertRecordMapper.insert(any(AlertRecordPO.class)))
                .thenAnswer(call -> { call.getArgument(0, AlertRecordPO.class).setId(100L); return 1; });
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), "AlertServiceImplTest"),
                AlertRecordPO.class);
    }

    @Test
    void saveAlertShouldFailForRetryWhenDuplicateWinnerCannotBeRead() {
        AlertRecord alert = buildAlert("alert-dup-1");
        when(alertRecordMapper.insert(any(AlertRecordPO.class)))
                .thenThrow(new DuplicateKeyException("Duplicate entry"));

        assertThrows(IllegalStateException.class, () -> alertService.saveAlert(alert));
    }

    @Test
    void saveAlertShouldReturnTrueWhenInserted() {
        AlertRecord alert = buildAlert("alert-ok-1");

        boolean saved = alertService.saveAlert(alert);

        assertTrue(saved);
        ArgumentCaptor<AlertRecordPO> captor = ArgumentCaptor.forClass(AlertRecordPO.class);
        verify(alertRecordMapper).insert(captor.capture());
        assertEquals(AlertLifecycleStatus.OPEN, captor.getValue().getLifecycleStatus());
        assertEquals(1, captor.getValue().getDedupCount());
        assertEquals("unknown", captor.getValue().getSourceExchange());
        assertTrue(captor.getValue().getFingerprint() != null && captor.getValue().getFingerprint().length() == 64);
    }

    @Test
    void systemMarketAlertUsesDeploymentWorkspaceWithoutInventingSource() {
        org.springframework.test.util.ReflectionTestUtils.setField(alertService, "systemTenantId", 7L);
        AlertRecord alert = buildAlert("system-market");
        alert.setTenantId(null);
        alert.setUserId(null);
        alert.setSourceExchange(" COMPOSITE ");
        alertService.ingestAlert(alert);
        assertEquals(7L, alert.getTenantId());
        assertEquals("composite", alert.getSourceExchange());
    }

    @Test
    void privateAlertWithoutTenantCannotFallIntoSystemWorkspace() {
        AlertRecord alert = buildAlert("invalid-private");
        alert.setTenantId(null);
        alert.setUserId(2L);
        assertThrows(IllegalArgumentException.class, () -> alertService.ingestAlert(alert));
        org.mockito.Mockito.verifyNoInteractions(alertRecordMapper);
    }

    @Test
    void ingestAlertShouldRequestBriefForHighSeverityCreatedAlert() {
        AlertRecord alert = buildAlert("alert-brief-high");
        alert.setSeverity(AlertSeverity.HIGH);
        when(alertRecordMapper.insert(any(AlertRecordPO.class))).thenAnswer(invocation -> {
            AlertRecordPO po = invocation.getArgument(0);
            po.setId(11L);
            return 1;
        });

        AlertIngestionResult result = alertService.ingestAlert(alert);

        assertEquals(AlertIngestionResult.Status.CREATED, result.status());
        assertEquals(11L, alert.getId());
        verify(alertBriefService).submitBriefGeneration(alert);
    }

    @Test
    void ingestAlertShouldDeferBriefRequestUntilTransactionCommit() {
        AlertRecord alert = buildAlert("alert-brief-after-commit");
        alert.setSeverity(AlertSeverity.CRITICAL);
        when(alertRecordMapper.insert(any(AlertRecordPO.class))).thenAnswer(invocation -> {
            AlertRecordPO po = invocation.getArgument(0);
            po.setId(13L);
            return 1;
        });

        TransactionSynchronizationManager.initSynchronization();
        try {
            AlertIngestionResult result = alertService.ingestAlert(alert);

            assertEquals(AlertIngestionResult.Status.CREATED, result.status());
            verify(alertBriefService, org.mockito.Mockito.never()).submitBriefGeneration(any());

            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);
            verify(alertBriefService).submitBriefGeneration(alert);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void ingestAlertShouldNotRequestBriefForMediumCreatedAlert() {
        AlertRecord alert = buildAlert("alert-brief-medium");
        alert.setSeverity(AlertSeverity.MEDIUM);

        AlertIngestionResult result = alertService.ingestAlert(alert);

        assertEquals(AlertIngestionResult.Status.CREATED, result.status());
        verify(alertBriefService, org.mockito.Mockito.never()).submitBriefGeneration(any());
    }

    @Test
    void ingestAlertShouldNotRequestBriefForDedupedAlert() {
        AlertRecordPO active = AlertRecordPO.fromDTO(buildAlert("alert-active-brief"));
        active.setId(12L);
        active.setTenantId(1L);
        active.setLifecycleStatus(AlertLifecycleStatus.OPEN);
        active.setFingerprint("fingerprint-brief");
        active.setDedupCount(1);

        AlertRecord incoming = buildAlert("alert-incoming-brief");
        incoming.setFingerprint("fingerprint-brief");
        incoming.setSeverity(AlertSeverity.HIGH);
        when(alertRecordMapper.selectOne(any())).thenReturn(active);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        AlertIngestionResult result = alertService.ingestAlert(incoming);

        assertEquals(AlertIngestionResult.Status.DEDUPED, result.status());
        verify(alertBriefService, org.mockito.Mockito.never()).submitBriefGeneration(any());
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
        ArgumentCaptor<LambdaUpdateWrapper<AlertRecordPO>> updateCaptor = lambdaUpdateWrapperCaptor();
        verify(alertRecordMapper).update(any(), updateCaptor.capture());
        assertTrue(updateCaptor.getValue().getSqlSet()
                .contains("typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler"));
    }

    @Test
    void ingestAlertShouldNotMoveSeenTimeBackForLateDuplicate() {
        AlertRecordPO active = AlertRecordPO.fromDTO(buildAlert("alert-active-late"));
        active.setId(72L);
        active.setTenantId(1L);
        active.setLifecycleStatus(AlertLifecycleStatus.OPEN);
        active.setFingerprint("fingerprint-late");
        active.setDedupCount(2);
        LocalDateTime existingLastSeen = LocalDateTime.of(2026, 4, 20, 12, 5);
        active.setLastSeenAt(existingLastSeen);

        AlertRecord incoming = buildAlert("alert-incoming-late");
        incoming.setFingerprint("fingerprint-late");
        incoming.setTriggerTime(LocalDateTime.of(2026, 4, 20, 12, 2));
        when(alertRecordMapper.selectOne(any())).thenReturn(active);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        AlertIngestionResult result = alertService.ingestAlert(incoming);

        assertEquals(AlertIngestionResult.Status.DEDUPED, result.status());
        assertEquals(existingLastSeen, incoming.getLastSeenAt());
        assertEquals(existingLastSeen, active.getLastSeenAt());
    }

    @Test
    void ingestAlertShouldRetryOptimisticallyWithoutLosingDedupCount() {
        AlertRecordPO stale = AlertRecordPO.fromDTO(buildAlert("alert-active-stale"));
        stale.setId(70L);
        stale.setTenantId(1L);
        stale.setLifecycleStatus(AlertLifecycleStatus.OPEN);
        stale.setFingerprint("fingerprint-concurrent");
        stale.setDedupCount(2);
        AlertRecordPO refreshed = AlertRecordPO.fromDTO(stale.toDTO());
        refreshed.setId(70L);
        refreshed.setDedupCount(3);
        AlertRecord incoming = buildAlert("alert-incoming-concurrent");
        incoming.setFingerprint("fingerprint-concurrent");
        when(alertRecordMapper.selectOne(any())).thenReturn(stale);
        when(alertRecordMapper.update(any(), any())).thenReturn(0, 1);
        when(alertRecordMapper.selectById(70L)).thenReturn(refreshed);

        AlertIngestionResult result = alertService.ingestAlert(incoming);

        assertEquals(AlertIngestionResult.Status.DEDUPED, result.status());
        assertEquals(4, incoming.getDedupCount());
        verify(alertRecordMapper, org.mockito.Mockito.times(2)).update(any(), any());
    }

    @Test
    void ingestAlertShouldUseSeverityFromSuccessfulOptimisticAttempt() {
        AlertRecordPO stale = AlertRecordPO.fromDTO(buildAlert("alert-severity-stale"));
        stale.setId(71L);
        stale.setTenantId(1L);
        stale.setLifecycleStatus(AlertLifecycleStatus.OPEN);
        stale.setFingerprint("fingerprint-severity-concurrent");
        stale.setSeverity(AlertSeverity.MEDIUM);
        stale.setDedupCount(2);
        AlertRecordPO refreshed = AlertRecordPO.fromDTO(stale.toDTO());
        refreshed.setId(71L);
        refreshed.setSeverity(AlertSeverity.CRITICAL);
        refreshed.setDedupCount(3);
        AlertRecord incoming = buildAlert("alert-severity-incoming");
        incoming.setFingerprint("fingerprint-severity-concurrent");
        incoming.setSeverity(AlertSeverity.HIGH);
        when(alertRecordMapper.selectOne(any())).thenReturn(stale);
        when(alertRecordMapper.update(any(), any())).thenReturn(0, 1);
        when(alertRecordMapper.selectById(71L)).thenReturn(refreshed);

        AlertIngestionResult result = alertService.ingestAlert(incoming);

        assertEquals(AlertIngestionResult.Status.DEDUPED, result.status());
        assertFalse(result.shouldNotify());
        assertEquals(AlertSeverity.CRITICAL, incoming.getSeverity());
        assertEquals(4, incoming.getDedupCount());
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
        authenticateAlertUser("ROLE_USER");
        AlertRecordPO active = AlertRecordPO.fromDTO(buildAlert("alert-resolve"));
        active.setId(9L);
        active.setTenantId(1L);
        active.setLifecycleStatus(AlertLifecycleStatus.OPEN);
        when(alertRecordMapper.selectById(9L)).thenReturn(active);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        boolean resolved = alertService.resolveAlert(9L);

        assertTrue(resolved);
        verify(alertRecordMapper).update(any(), any());
        // 解除成功必须触发案例自动归档旁路
        verify(alertCaseIndexService).indexResolvedAlertAsync(active);
    }

    @Test
    void resolveAlertShouldNotIndexCaseWhenAlertMissing() {
        when(alertRecordMapper.selectById(404L)).thenReturn(null);

        assertFalse(alertService.resolveAlert(404L));

        org.mockito.Mockito.verifyNoInteractions(alertCaseIndexService);
    }

    @Test
    void updateAlertExplanationShouldUseJsonTypeHandlerForMetadata() {
        authenticateAlertUser("ROLE_USER");
        AlertRecordPO active = AlertRecordPO.fromDTO(buildAlert("alert-explain"));
        active.setId(10L);
        active.setTenantId(1L);
        active.setMetadata(Map.of("score", 95));
        when(alertRecordMapper.selectById(10L)).thenReturn(active);
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        alertService.updateAlertExplanation(10L, "explanation text");

        ArgumentCaptor<LambdaUpdateWrapper<AlertRecordPO>> updateCaptor = lambdaUpdateWrapperCaptor();
        verify(alertRecordMapper).update(any(), updateCaptor.capture());
        String sqlSet = updateCaptor.getValue().getSqlSet();
        assertTrue(sqlSet.contains("metadata"));
        assertTrue(sqlSet.contains("typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler"));
    }

    @Test
    void administratorCannotReadOrChangeAnotherTenantsAlert() {
        authenticateAlertUser("ROLE_ADMIN");
        AlertRecordPO foreign = AlertRecordPO.fromDTO(buildAlert("foreign-alert"));
        foreign.setTenantId(2L);
        when(alertRecordMapper.selectById(9L)).thenReturn(foreign);
        when(alertRecordMapper.selectByAlertId("foreign-alert")).thenReturn(foreign);

        assertNull(alertService.getAlertById(9L));
        assertNull(alertService.getAlertByExternalId("foreign-alert"));
        assertFalse(alertService.resolveAlert(9L));
        alertService.updateAlertExplanation(9L, "explanation");
        verify(alertRecordMapper, org.mockito.Mockito.never()).update(any(), any());

        foreign.setTenantId(1L);
        foreign.setUserId(8L);
        assertNotNull(alertService.getAlertById(9L));
    }

    @Test
    void getArbitrageWorkbenchItemsShouldMapMainlineAlertMetadata() {
        authenticateAlertUser("ROLE_USER");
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
        authenticateAlertUser("ROLE_USER");
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            when(alertRecordMapper.getAlertStatistics(any(), any(), any(), any())).thenReturn(Map.of());

            alertService.getAlertStatistics(null, null);

            ArgumentCaptor<LocalDateTime> startCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
            ArgumentCaptor<LocalDateTime> endCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(alertRecordMapper).getAlertStatistics(startCaptor.capture(), endCaptor.capture(), any(), any());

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

    /**
     * 套利工作台项必须把 Flink 输出的成本分解 metadata
     * （netSpreadPct/grossSpreadPct/roundTripCost/各腿费率）映射为 *_pct 字段，
     * 供前端渲染"毛 − 成本 = 净"瀑布。roundTripCost 等为小数比例 → ×100 转 %。
     */
    @Test
    void arbitrageWorkbenchItemExposesCostBreakdown() {
        authenticateAlertUser("ROLE_USER");
        AlertRecord arb = AlertRecord.builder()
                .alertId("arb-1")
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY)
                .severity(AlertSeverity.MEDIUM)
                .symbol("BTC-USDT")
                .changePercent(BigDecimal.valueOf(0.25)) // 净价差% 兜底
                .triggerTime(DateTimeUtil.nowUtc())
                .metadata(Map.ofEntries(
                        Map.entry("minExchange", "okx"),
                        Map.entry("maxExchange", "binance"),
                        Map.entry("minPrice", 60000.0),
                        Map.entry("maxPrice", 60300.0),
                        Map.entry("netSpreadPct", 0.25),
                        Map.entry("grossSpreadPct", 0.5),
                        Map.entry("roundTripCost", 0.0025), // 小数 → 0.25%
                        Map.entry("buyLegFee", 0.001),      // → 0.1%
                        Map.entry("sellLegFee", 0.001),     // → 0.1%
                        Map.entry("slippageBuffer", 0.0005), // → 0.05%
                        Map.entry("confidence", 0.7)))
                .build();
        AlertRecordPO po = AlertRecordPO.fromDTO(arb);
        po.setTenantId(1L);
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(po));

        List<Map<String, Object>> items = alertService.getArbitrageWorkbenchItems(
                "BTC-USDT", null, null, 24, 50);

        assertEquals(1, items.size());
        Map<String, Object> item = items.get(0);
        assertEquals(0.25, ((Number) item.get("net_spread_pct")).doubleValue(), 1e-9);
        assertEquals(0.5, ((Number) item.get("gross_spread_pct")).doubleValue(), 1e-9);
        assertEquals(0.25, ((Number) item.get("round_trip_cost_pct")).doubleValue(), 1e-9);
        assertEquals(0.1, ((Number) item.get("buy_leg_fee_pct")).doubleValue(), 1e-9);
        assertEquals(0.1, ((Number) item.get("sell_leg_fee_pct")).doubleValue(), 1e-9);
        assertEquals(0.05, ((Number) item.get("slippage_buffer_pct")).doubleValue(), 1e-9);
        assertEquals(0.7, ((Number) item.get("confidence")).doubleValue(), 1e-9);
        // spread_pct 维持净价差语义（前端排序/展示真实可套利空间）
        assertEquals(0.25, ((Number) item.get("spread_pct")).doubleValue(), 1e-9);
    }

    @Test
    void arbitrageZeroMustNotBeReplacedByLegacyValueOrLoseZeroFees() {
        authenticateAlertUser("ROLE_USER");
        AlertRecord arb = AlertRecord.builder()
                .alertId("arb-zero").alertType(AlertType.ARBITRAGE_OPPORTUNITY)
                .symbol("BTC-USDT").changePercent(BigDecimal.ONE)
                .triggerTime(DateTimeUtil.nowUtc())
                .metadata(Map.of("minExchange", "okx", "maxExchange", "binance",
                        "netSpreadPct", 0.0, "grossSpreadPct", 0.0, "roundTripCost", 0.0,
                        "buyLegFee", 0.0, "confidence", false)).build();
        AlertRecordPO po = AlertRecordPO.fromDTO(arb);
        po.setTenantId(1L);
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(po));
        Map<String, Object> item = alertService.getArbitrageWorkbenchItems(
                "BTC-USDT", null, null, 24, 50).getFirst();
        assertEquals(0.0, item.get("net_spread_pct"));
        assertEquals(0.0, item.get("gross_spread_pct"));
        assertEquals(0.0, item.get("round_trip_cost_pct"));
        assertEquals(0.0, item.get("buy_leg_fee_pct"));
        assertNull(item.get("sell_leg_fee_pct"));
        assertNull(item.get("confidence"));
    }
}
