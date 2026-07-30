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
 *
 * @author Qingyang Han
 * @since 1.0.0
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
    @DisplayName("recallTop — 当配置关闭案例库时，直接截断并返回空列表")
    void testRecallTopWhenDisabled() {
        cognitionProperties.getCaselib().setEnabled(false);

        MarketEvent trigger = MarketEvent.builder()
                .eventId("trig-001")
                .symbol("BTC_USDT")
                .eventType("ALERT")
                .triggerTime(LocalDateTime.now())
                .build();

        List<Map<String, Object>> result = service.recallTop(trigger, 3);
        assertNotNull(result);
        assertTrue(result.isEmpty());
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
        when(pgvectorClient.findSimilar(mockVector, 3)).thenReturn(List.of(similarRecord));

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
    @DisplayName("backfillPendingCases — 后台回标未抓取到后市 K 线，标记为 FAILED 异常退场")
    void testBackfillPendingCasesFetchNoKlines() {
        CaseRecord pending = CaseRecord.builder()
                .caseId("pending-fail")
                .symbol("BTC_USDT")
                .triggerTime(LocalDateTime.now().minusHours(3))
                .status("PENDING")
                .build();

        when(pgvectorClient.findPendingCases(any(LocalDateTime.class))).thenReturn(List.of(pending));
        when(klineSource.windowAround(any(MarketEvent.class), eq(0), eq(120))).thenReturn(Collections.emptyList());

        service.backfillPendingCases();

        verify(pgvectorClient).updateStatus(
                eq("pending-fail"),
                eq("FAILED"),
                isNull(),
                isNull(),
                isNull(),
                isNull(),
                contains("未获取到后市 2 小时内的 K 线序列")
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
        // 制造以 100.0 起步，30分钟跌到最低 90.0（最大回撤 10%），收盘 95.0；2小时涨到最高 120.0，跌回最低 85.0，最终收在 110.0 的连续行情
        // K 线 1：12:00 -> 开 100，收 98，低 98，高 100
        postKlines.add(createKline(triggerTime, 100.0, 100.0, 98.0, 98.0));
        // K 线 2：12:20 -> 开 98，收 95，低 90.0，高 99.0
        postKlines.add(createKline(triggerTime.plusMinutes(20), 98.0, 99.0, 90.0, 95.0)); // 30m 内最低 90，在此处 peak=100，低点=90，回撤=10%
        // K 线 3：12:50 -> 开 95，收 115，低 93.0，高 120.0 (超过 30m 边界，但在 2h 内，触发新高 peak=120)
        postKlines.add(createKline(triggerTime.plusMinutes(50), 95.0, 120.0, 93.0, 115.0));
        // K 线 4：13:30 -> 开 115，收 110，低 85.0，高 115.0 (2h 内最低 85.0，此处相对于 peak=120 的回撤为 (120-85)/120 = 29.167%)
        postKlines.add(createKline(triggerTime.plusHours(1).plusMinutes(30), 115.0, 115.0, 85.0, 110.0));

        when(pgvectorClient.findPendingCases(any(LocalDateTime.class))).thenReturn(List.of(pending));
        when(klineSource.windowAround(any(MarketEvent.class), eq(0), eq(120))).thenReturn(postKlines);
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
