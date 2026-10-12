package com.crypto.cognition.caselib;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.KlineSource;
import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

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
                .eventId("trig-001")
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
                .eventId("trig-002")
                .symbol("ETH_USDT")
                .eventType("ALERT_VOLUME")
                .triggerTime(LocalDateTime.now())
                .message("ETH成交量激增")
                .build();

        List<KlineData> mockKlines = List.of(KlineData.builder().build());
        double[] mockVector = new double[30];
        mockVector[0] = 0.05; // 设一个测试特征值

        CaseRecord similarRecord = CaseRecord.builder()
                .caseId("case-similar-01")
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
        when(pgvectorClient.save(any(CaseRecord.class))).thenReturn(true);
        when(pgvectorClient.findSimilar(mockVector, 3, "trig-002")).thenReturn(List.of(similarRecord));

        List<Map<String, Object>> result = service.recallTop(trigger, 3);
        assertNotNull(result);
        assertEquals(1, result.size());

        Map<String, Object> map = result.get(0);
        assertEquals("case-similar-01", map.get("case_id"));
        assertEquals(0.95, map.get("similarity"));
        assertEquals(0.02, map.get("post_return_30m"));

        // 验证存档的 CaseRecord 必须为 PENDING 状态
        ArgumentCaptor<CaseRecord> recordCaptor = ArgumentCaptor.forClass(CaseRecord.class);
        verify(pgvectorClient).save(recordCaptor.capture());
        CaseRecord saved = recordCaptor.getValue();
        assertEquals("trig-002", saved.getCaseId());
        assertEquals("PENDING", saved.getStatus());
        assertArrayEquals(mockVector, saved.getFeatureVector());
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
                isNull(),
                isNull(),
                isNull(),
                isNull(),
                eq("后市 K 线窗口尚未完整或数据源暂不可用")
        );
    }

    @Test
    @DisplayName("backfillPendingCases — 核心回标计算精度校验，包括 30m/2h 的收益率和最大回撤算术逻辑的完全正确性验证")
    void testBackfillPendingCasesCalculationSuccess() {
        LocalDateTime triggerTime = LocalDateTime.of(2026, 5, 21, 12, 0, 0);
        CaseRecord pending = CaseRecord.builder()
                .caseId("pending-success")
                .symbol("BTC_USDT")
                .eventType("ALERT")
                .triggerTime(triggerTime)
                .status("PENDING")
                .build();

        List<KlineData> postKlines = new ArrayList<>();
        // 制造以 100.0 起步，30 分钟跌到最低 90.0（最大回撤 10%），收盘 95.0；
        // 2 小时内再涨到 120.0，跌到 85.0，最终收在 110.0。closeTime 必须包含精确结算点。
        for (int minute = 0; minute < 120; minute++) {
            postKlines.add(createKline(triggerTime.plusMinutes(minute), 100, 100, 100, 100));
        }
        postKlines.set(0, createKline(triggerTime, 100.0, 100.0, 98.0, 98.0));
        postKlines.set(20, createKline(triggerTime.plusMinutes(20), 98.0, 99.0, 90.0, 95.0));
        postKlines.set(29, createKline(triggerTime.plusMinutes(29), 95.0, 95.0, 93.0, 95.0));
        postKlines.set(119, createKline(triggerTime.plusHours(1).plusMinutes(59), 115.0, 120.0, 85.0, 110.0));

        when(pgvectorClient.findPendingCases(any(LocalDateTime.class))).thenReturn(List.of(pending));
        when(klineSource.windowAround(any(MarketEvent.class), eq(0), eq(120))).thenReturn(List.copyOf(postKlines));
        when(pgvectorClient.updateStatus(anyString(), anyString(), any(), any(), any(), any(), any())).thenReturn(true);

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

        ArgumentCaptor<Double> return30mCaptor = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> return2hCaptor = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> dd30mCaptor = ArgumentCaptor.forClass(Double.class);
        ArgumentCaptor<Double> dd2hCaptor = ArgumentCaptor.forClass(Double.class);

        verify(pgvectorClient).updateStatus(
                eq("pending-success"),
                eq("COMPLETED"),
                return30mCaptor.capture(),
                return2hCaptor.capture(),
                dd30mCaptor.capture(),
                dd2hCaptor.capture(),
                isNull()
        );

        assertEquals(-0.05, return30mCaptor.getValue(), 1e-6);
        assertEquals(0.10, return2hCaptor.getValue(), 1e-6);
        assertEquals(0.10, dd30mCaptor.getValue(), 1e-6);
        assertEquals(0.2916666666666667, dd2hCaptor.getValue(), 1e-6);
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
        verify(pgvectorClient).updateStatus(eq("gap"), eq("WAITING_DATA"), isNull(), isNull(), isNull(), isNull(), anyString());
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
        verify(pgvectorClient).updateStatus(eq("invalid"), eq("WAITING_DATA"), isNull(), isNull(), isNull(), isNull(), anyString());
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
        verify(pgvectorClient).updateStatus(eq("broken"), eq("WAITING_DATA"), isNull(), isNull(), isNull(), isNull(), anyString());
        verify(pgvectorClient).updateStatus(eq("next"), eq("WAITING_DATA"), isNull(), isNull(), isNull(), isNull(), anyString());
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
