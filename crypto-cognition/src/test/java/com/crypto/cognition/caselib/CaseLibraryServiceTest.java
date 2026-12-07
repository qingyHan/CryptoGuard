package com.crypto.cognition.caselib;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.cognition.caselib.model.CaseOutcome;
import com.crypto.cognition.caselib.model.CaseAnchor;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.model.CaseReference;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.KlineSource;
import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * {@link CaseLibraryService} 单元测试类。
 * <p>
 * 测试核心案例库的业务协调能力，包括配置开关判断、特征生成协同、事件自动存档、向量库相似度召回以及
 * 后台定时回标算术逻辑的完备性与异常容错测试。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("CaseLibraryService — 案例库核心服务与后台回标调度")
class CaseLibraryServiceTest {

    @Mock
    private PgvectorClient pgvectorClient;
    @Mock
    private FeatureVectorizer featureVectorizer;
    @Mock
    private KlineSource klineSource;

    private final CaseReader reader = new CaseReader(1, 7, false);
    private CognitionProperties cognitionProperties;
    private CaseLibraryService service;

    @BeforeEach
    void setUp() {
        cognitionProperties = new CognitionProperties();
        // 默认启用认知模块与案例库功能
        cognitionProperties.setEnabled(true);
        cognitionProperties.getCaselib().setEnabled(true);

        service = new CaseLibraryService(
                pgvectorClient, featureVectorizer, klineSource, cognitionProperties, (taskName, action) -> {
                    action.run();
                    return true;
                });
    }

    @Test
    @DisplayName("recallTop — 关闭的案例库不可被当作真实零匹配")
    void testRecallTopWhenDisabled() {
        cognitionProperties.getCaselib().setEnabled(false);

        MarketEvent trigger = MarketEvent.builder()
                .eventId("trig-001").caseReference(reference("trig-001")).caseOwnerId(7L).caseReader(reader)
                .symbol("BTC_USDT")
                .eventType("ALERT")
                .triggerTime(LocalDateTime.now())
                .build();

        assertThrows(IllegalStateException.class, () -> service.recallTop(trigger, 3));
        // 绝不发生下游查询和持久化交互
        verifyNoInteractions(klineSource, featureVectorizer, pgvectorClient);
    }

    @Test
    @DisplayName("recallTop — 正常召回链路下，验证历史K线提取、向量化、PENDING存档以及相似案列召回完整协同")
    void testRecallTopSuccess() {
        MarketEvent trigger = MarketEvent.builder()
                .eventId("trig-002").caseReference(reference("trig-002")).caseOwnerId(7L).caseReader(reader)
                .symbol("ETH_USDT")
                .eventType("ALERT_VOLUME")
                .triggerTime(LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES))
                .message("ETH成交量激增")
                .build();

        List<KlineData> mockKlines = List.of(KlineData.builder().symbol(trigger.getSymbol()).interval("1m")
                .openTime(trigger.getTriggerTime().minusMinutes(1)).closeTime(trigger.getTriggerTime()).build());
        double[] mockVector = new double[30];
        mockVector[0] = 0.05; // 设一个测试特征值

        CaseRecord similarRecord = CaseRecord.builder()
                .caseId(reference("case-similar-01").caseId()).reference(reference("case-similar-01")).ownerId(7L)
                .symbol("ETH_USDT")
                .triggerTime(LocalDateTime.now().minusDays(1))
                .eventType("ALERT_VOLUME")
                .message("历史量能激增")
                .postReturn30m(0.02)
                .postReturn2h(0.05)
                .maxDrawdown30m(0.005)
                .maxDrawdown2h(0.01)
                .similarity(0.95)
                .build();

        when(klineSource.windowAround(eq(trigger), eq(60), eq(0))).thenReturn(mockKlines);
        when(featureVectorizer.vectorize(mockKlines)).thenReturn(mockVector);
        when(pgvectorClient.findAnchor(trigger.getCaseReference())).thenReturn(Optional.empty(), Optional.of(
                new CaseAnchor(trigger.getCaseReference(), 7L, trigger.getSymbol(), trigger.getTriggerTime().truncatedTo(ChronoUnit.MICROS), trigger.getEventType(), trigger.getMessage(), true)));
        when(pgvectorClient.findSimilarForCase(reference("trig-002"), reader, 3)).thenReturn(Optional.of(List.of(similarRecord)));

        List<Map<String, Object>> result = service.recallTop(trigger, 3);
        assertNotNull(result);
        assertEquals(1, result.size());

        Map<String, Object> map = result.get(0);
        assertEquals(reference("case-similar-01").caseId(), map.get("case_id"));
        assertEquals("case-similar-01", map.get("event_id"));
        assertEquals(1L, map.get("event_revision"));
        assertEquals(0.95, map.get("similarity"));
        assertEquals(0.02, map.get("post_return_30m"));

        // 验证存档的 CaseRecord 必须为 PENDING 状态
        ArgumentCaptor<CaseRecord> recordCaptor = ArgumentCaptor.forClass(CaseRecord.class);
        verify(pgvectorClient).saveIfAbsent(recordCaptor.capture());
        CaseRecord saved = recordCaptor.getValue();
        assertEquals(reference("trig-002").caseId(), saved.getCaseId());
        assertEquals("PENDING", saved.getStatus());
        assertArrayEquals(mockVector, saved.getFeatureVector());
    }

    @Test
    void savedRecallSerializesTheSharedFactContractWithRealZerosAndUtcTimes() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var expected = json.readTree(java.nio.file.Files.readString(
                java.nio.file.Path.of("..", "tests", "fixtures", "case-recall.json")));
        CaseRecord record = CaseRecord.builder().caseId(reference("historical-1").caseId()).reference(reference("historical-1")).ownerId(7L).symbol("BTC-USDT")
                .triggerTime(LocalDateTime.parse("2026-12-01T00:00:00.123456")).eventType("PRICE_SURGE")
                .message("合成历史事件").similarity(1d).postReturn30m(0d).postReturn2h(0.05)
                .maxDrawdown30m(0d).maxDrawdown2h(0.01).status("COMPLETED")
                .outcomeWindowEnd(LocalDateTime.parse("2026-12-01T02:01:00"))
                .outcomeAvailableAt(LocalDateTime.parse("2026-12-01T02:01:05"))
                .knowledgeCutoff(LocalDateTime.parse("2026-12-01T03:00:00"))
                .createdAt(LocalDateTime.parse("2026-12-01T00:01:00")).build();
        when(pgvectorClient.findSimilarForCase(reference("anchor-1"), reader, 5)).thenReturn(Optional.of(List.of(record)));
        var actual = service.recallSaved("anchor-1", 1, reader, 5);
        assertTrue(actual.available());
        assertEquals(expected.path("cases"), json.readTree(json.writeValueAsString(actual.cases())));
    }

    @Test
    @DisplayName("backfillPendingCases — 后台回标无pending数据时直接优雅退出")
    void testBackfillPendingCasesEmpty() {
        when(pgvectorClient.findPendingCases(any(LocalDateTime.class))).thenReturn(Collections.emptyList());

        service.backfillPendingCases();

        verify(pgvectorClient).findPendingCases(any(LocalDateTime.class));
        verifyNoMoreInteractions(klineSource, pgvectorClient);
    }

    @Test
    void backfillReadFailureEscapesTheScheduledActionInsteadOfCompletingNormally() {
        when(pgvectorClient.findPendingCases(any())).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("synthetic pending outage"));
        assertThrows(org.springframework.dao.DataAccessResourceFailureException.class, service::backfillPendingCases);
        verifyNoInteractions(klineSource);
    }

    @Test
    void backfillWriteFailureCannotBecomeAFalseFailedCalculation() {
        LocalDateTime trigger = com.crypto.common.utils.DateTimeUtil.nowUtc().minusHours(3).truncatedTo(ChronoUnit.MINUTES);
        when(pgvectorClient.findPendingCases(any())).thenReturn(List.of(CaseRecord.builder()
                .caseId("write-fault").symbol("BTC-USDT").triggerTime(trigger).build()));
        List<KlineData> rows = new ArrayList<>();
        for (int minute = 0; minute < 120; minute++) rows.add(createKline(trigger.plusMinutes(minute), 100, 100, 100, 100));
        when(klineSource.windowAround(any(), eq(0), eq(120))).thenReturn(rows);
        when(pgvectorClient.completeOutcome(eq("write-fault"), any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic outcome outage"));
        assertThrows(org.springframework.dao.DataAccessResourceFailureException.class, service::backfillPendingCases);
        verify(pgvectorClient, never()).updateStatus(any(), eq("FAILED"), any());
    }

    @Test
    @DisplayName("backfillPendingCases — 后市数据暂不可用时保留 WAITING_DATA，不伪造失败")
    void testBackfillPendingCasesFetchNoKlines() {
        CaseRecord pending = CaseRecord.builder()
                .caseId("pending-waiting")
                .symbol("BTC_USDT")
                .triggerTime(LocalDateTime.now().minusHours(3))
                .status("PENDING")
                .build();

        when(pgvectorClient.findPendingCases(any(LocalDateTime.class))).thenReturn(List.of(pending));
        when(klineSource.windowAround(any(MarketEvent.class), eq(0), eq(120))).thenReturn(Collections.emptyList());

        service.backfillPendingCases();

        verify(pgvectorClient).updateStatus(
                eq("pending-waiting"),
                eq("WAITING_DATA"),
                eq("后市 K 线窗口尚未完整或数据源暂不可用")
        );
    }

    @ParameterizedTest
    @CsvSource({"0,0", "0,1", "0,1000", "30,1"})
    @DisplayName("收益和回撤采用相同的 30/120 根完整分钟线，不取第 121 根")
    void testBackfillPendingCasesCalculationSuccess(int triggerSecond, long closeOffsetMillis) {
        LocalDateTime triggerTime = LocalDateTime.of(2026, 5, 21, 12, 0, triggerSecond);
        LocalDateTime start = triggerTime.truncatedTo(ChronoUnit.MINUTES);
        if (triggerSecond > 0) start = start.plusMinutes(1);
        CaseRecord pending = CaseRecord.builder()
                .caseId("pending-success")
                .symbol("BTC_USDT")
                .eventType("ALERT")
                .triggerTime(triggerTime)
                .status("PENDING")
                .build();

        List<KlineData> postKlines = new ArrayList<>();
        // 制造以 100.0 起步，30 分钟跌到最低 90.0（最大回撤 10%），收盘 95.0；
        // 2 小时内再涨到 120.0，跌到 85.0，最终收在 110.0；额外一分钟的极端价格不参与。
        for (int minute = 0; minute < (triggerSecond == 0 ? 121 : 120); minute++) {
            postKlines.add(createKline(start.plusMinutes(minute), 100, 100, 100, 100));
        }
        postKlines.set(0, createKline(start, 100.0, 100.0, 98.0, 98.0));
        postKlines.set(20, createKline(start.plusMinutes(20), 98.0, 99.0, 90.0, 95.0));
        postKlines.set(29, createKline(start.plusMinutes(29), 95.0, 95.0, 93.0, 95.0));
        postKlines.set(119, createKline(start.plusMinutes(119), 115.0, 120.0, 85.0, 110.0));
        if (triggerSecond == 0) postKlines.set(120, createKline(start.plusMinutes(120), 100, 10_000, 1, 10_000));
        postKlines.forEach(bar -> bar.setCloseTime(bar.getCloseTime().minusNanos(closeOffsetMillis * 1_000_000)));

        when(pgvectorClient.findPendingCases(any(LocalDateTime.class))).thenReturn(List.of(pending));
        when(klineSource.windowAround(any(MarketEvent.class), eq(0), eq(120))).thenReturn(List.copyOf(postKlines));
        when(pgvectorClient.completeOutcome(anyString(), any())).thenReturn(true);

        service.backfillPendingCases();

        // 验证计算出的精确数值：
        // 1. 起始基准价格 = K线1的Open = 100.0
        // 2. 30分钟区间 (K线1、K线2均在范围内)：
        //    - 30分钟收益率 = (K线2的Close - 100.0) / 100.0 = (95.0 - 100.0) / 100.0 = -0.05 (-5.0%)
        //    - 30分钟最大回撤 = (100.0 - 90.0) / 100.0 = 0.10 (10.0%)
        // 3. 2小时区间 (全部 K 线均在范围内)：
        //    - 2小时收益率 = (K线4的Close - 100.0) / 100.0 = (110.0 - 100.0) / 100.0 = 0.10 (10.0%)
        //    - 2小时最大回撤：
        //      - K线1: peak=100, low=98 => DD=(100-98)/100=2%
        //      - K线2: peak=100, low=90 => DD=(100-90)/100=10%
        //      - K线3: peak=120, low=93 => DD=(120-93)/120=22.5%
        //      - K线4: peak=120, low=85 => DD=(120-85)/120=29.167%
        //      最大回撤值 = 0.29166666... (约 29.17%)

        var captured = ArgumentCaptor.forClass(CaseOutcome.class);
        verify(pgvectorClient).completeOutcome(eq("pending-success"), captured.capture());
        CaseOutcome outcome = captured.getValue();
        assertEquals(-0.05, outcome.return30m(), 1e-6);
        assertEquals(0.10, outcome.return2h(), 1e-6);
        assertEquals(0.10, outcome.maxDrawdown30m(), 1e-6);
        assertEquals(0.2916666666666667, outcome.maxDrawdown2h(), 1e-6);
        assertEquals(start.plusHours(2), outcome.windowEnd());
    }

    @Test
    @DisplayName("结算端点齐全但中间缺失的窗口不得标记完成")
    void incompleteWindowMustWait() {
        LocalDateTime trigger = com.crypto.common.utils.DateTimeUtil.nowUtc().minusHours(3).withSecond(0).withNano(0);
        when(pgvectorClient.findPendingCases(any())).thenReturn(List.of(CaseRecord.builder()
                .caseId("gap").symbol("BTC_USDT").triggerTime(trigger).build()));
        when(klineSource.windowAround(any(), eq(0), eq(120))).thenReturn(new ArrayList<>(List.of(
                createKline(trigger, 100, 100, 100, 100),
                createKline(trigger.plusMinutes(29), 100, 100, 100, 100),
                createKline(trigger.plusMinutes(119), 100, 100, 100, 100))));
        service.backfillPendingCases();
        verify(pgvectorClient).updateStatus(eq("gap"), eq("WAITING_DATA"), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"duplicate", "null-row", "invalid-price", "future", "late-start"})
    @DisplayName("不完整或非法分钟窗口保持等待，不污染回标数值")
    void invalidOutcomeWindowMustWait(String defect) {
        LocalDateTime trigger = com.crypto.common.utils.DateTimeUtil.nowUtc()
                .minusHours("future".equals(defect) ? 1 : 3).withSecond(0).withNano(0);
        List<KlineData> rows = new ArrayList<>();
        for (int i = 0; i < 121; i++) rows.add(createKline(trigger.plusMinutes(i), 100, 100, 100, 100));
        switch (defect) {
            case "duplicate" -> rows.set(20, rows.get(19));
            case "null-row" -> rows.set(20, null);
            case "invalid-price" -> rows.get(20).setLow(BigDecimal.valueOf(-1));
            case "late-start" -> rows.subList(0, 3).clear();
            default -> { }
        }
        when(pgvectorClient.findPendingCases(any())).thenReturn(List.of(CaseRecord.builder()
                .caseId("invalid").symbol("BTC_USDT").triggerTime(trigger).build()));
        when(klineSource.windowAround(any(), eq(0), eq(120))).thenReturn(rows);
        service.backfillPendingCases();
        verify(pgvectorClient).updateStatus(eq("invalid"), eq("WAITING_DATA"), anyString());
    }

    @Test
    @DisplayName("单例数据源故障不会阻断整个回标批次")
    void sourceFailureDoesNotStopBatch() {
        LocalDateTime trigger = com.crypto.common.utils.DateTimeUtil.nowUtc().minusHours(3);
        when(pgvectorClient.findPendingCases(any())).thenReturn(List.of(
                CaseRecord.builder().caseId("broken").symbol("BTC_USDT").triggerTime(trigger).build(),
                CaseRecord.builder().caseId("next").symbol("BTC_USDT").triggerTime(trigger).build()));
        when(klineSource.windowAround(any(), eq(0), eq(120)))
                .thenThrow(new IllegalStateException("offline")).thenReturn(List.of());
        service.backfillPendingCases();
        verify(pgvectorClient).updateStatus(eq("broken"), eq("WAITING_DATA"), anyString());
        verify(pgvectorClient).updateStatus(eq("next"), eq("WAITING_DATA"), anyString());
    }

    private CaseReference reference(String id) {
        return new CaseReference(reader.tenantId(), id, 1);
    }

    private KlineData createKline(LocalDateTime time, double open, double high, double low, double close) {
        return KlineData.builder()
                .symbol("BTC_USDT")
                .interval("1m")
                .openTime(time)
                .closeTime(time.plusMinutes(1))
                .open(BigDecimal.valueOf(open))
                .high(BigDecimal.valueOf(high))
                .low(BigDecimal.valueOf(low))
                .close(BigDecimal.valueOf(close))
                .volume(BigDecimal.TEN)
                .trades(5)
                .build();
    }
}
