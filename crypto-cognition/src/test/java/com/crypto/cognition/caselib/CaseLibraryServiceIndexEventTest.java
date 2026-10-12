package com.crypto.cognition.caselib;

import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.cognition.config.CognitionProperties;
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

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link CaseLibraryService#indexEvent} —— 告警解决自动归档入口。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("CaseLibraryService.indexEvent — 自动索引与跨路径幂等")
class CaseLibraryServiceIndexEventTest {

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
        cognitionProperties.setEnabled(true);
        cognitionProperties.getCaselib().setEnabled(true);
        service = new CaseLibraryService(
                pgvectorClient, featureVectorizer, klineSource, cognitionProperties, (taskName, action) -> {
                    action.run();
                    return true;
                });
    }

    @Test
    @DisplayName("新案例：向量化并以 PENDING 入库，建档口径与 recallTop 一致")
    void shouldVectorizeAndSaveAsPending() {
        MarketEvent trigger = trigger("alert-idx-1");
        when(pgvectorClient.exists("alert-idx-1")).thenReturn(false);
        when(klineSource.windowAround(any(), anyInt(), anyInt()))
                .thenReturn(List.of(new KlineData()));
        when(featureVectorizer.vectorize(any())).thenReturn(new double[30]);
        when(pgvectorClient.save(any(CaseRecord.class))).thenReturn(true);

        assertTrue(service.indexEvent(trigger));

        ArgumentCaptor<CaseRecord> captor = ArgumentCaptor.forClass(CaseRecord.class);
        verify(pgvectorClient).save(captor.capture());
        assertEquals("alert-idx-1", captor.getValue().getCaseId());
        assertEquals("PENDING", captor.getValue().getStatus());
        assertEquals("BTC-USDT", captor.getValue().getSymbol());
        assertEquals("PRICE_SURGE", captor.getValue().getEventType());
    }

    @Test
    @DisplayName("跨路径幂等：案例已存在（如已被 Why 召回入库）→ 静默跳过且视为成功")
    void shouldSkipSilentlyWhenCaseAlreadyExists() {
        when(pgvectorClient.exists("alert-idx-dup")).thenReturn(true);

        assertTrue(service.indexEvent(trigger("alert-idx-dup")));

        verify(pgvectorClient, never()).save(any());
        verifyNoInteractions(klineSource, featureVectorizer);
    }

    @Test
    @DisplayName("跨路径幂等反向顺序：先 resolve 建档、后 Why 召回时不得重复 INSERT")
    void recallShouldReuseCaseIndexedByResolvePath() {
        MarketEvent trigger = trigger("alert-idx-resolve-first");
        List<KlineData> klines = List.of(new KlineData());
        double[] featureVector = new double[30];
        when(pgvectorClient.exists("alert-idx-resolve-first")).thenReturn(true);
        when(klineSource.windowAround(trigger, 60, 0)).thenReturn(klines);
        when(featureVectorizer.vectorize(klines)).thenReturn(featureVector);
        when(pgvectorClient.findSimilar(featureVector, 5, "alert-idx-resolve-first")).thenReturn(List.of());

        assertTrue(service.recallTop(trigger, 5).isEmpty());

        verify(pgvectorClient, never()).save(any());
        verify(pgvectorClient).findSimilar(featureVector, 5, "alert-idx-resolve-first");
    }

    @Test
    @DisplayName("案例库开关关闭时不做任何事")
    void shouldDoNothingWhenDisabled() {
        cognitionProperties.getCaselib().setEnabled(false);

        assertFalse(service.indexEvent(trigger("alert-idx-off")));

        verifyNoInteractions(pgvectorClient, klineSource, featureVectorizer);
    }

    @Test
    @DisplayName("入参不完整（无 eventId / 无 triggerTime）直接拒绝")
    void shouldRejectIncompleteTrigger() {
        assertFalse(service.indexEvent(null));
        assertFalse(service.indexEvent(MarketEvent.builder().eventId(" ").build()));
        assertFalse(service.indexEvent(MarketEvent.builder().eventId("x").build()));
        verifyNoInteractions(pgvectorClient);
    }

    @Test
    @DisplayName("入库失败如实返回 false（不抛异常）")
    void shouldReturnFalseWhenSaveFails() {
        when(pgvectorClient.exists("alert-idx-fail")).thenReturn(false);
        when(klineSource.windowAround(any(), anyInt(), anyInt())).thenReturn(List.of());
        when(featureVectorizer.vectorize(any())).thenReturn(new double[30]);
        when(pgvectorClient.save(any(CaseRecord.class))).thenReturn(false);

        assertFalse(service.indexEvent(trigger("alert-idx-fail")));
    }

    private MarketEvent trigger(String eventId) {
        return MarketEvent.builder()
                .eventId(eventId)
                .eventType("PRICE_SURGE")
                .symbol("BTC-USDT")
                .triggerTime(LocalDateTime.of(2026, 7, 26, 12, 0))
                .message("BTC price surge 5%")
                .build();
    }
}
