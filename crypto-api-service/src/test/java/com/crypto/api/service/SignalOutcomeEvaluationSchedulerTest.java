package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.ModelSignalOutcomeRecord;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.crypto.api.testsupport.MockitoGenericSupport.listCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SignalOutcomeEvaluationSchedulerTest {

    @Mock
    private FeatureModelRepository featureModelRepository;

    @Mock
    private ClickHouseRepository clickHouseRepository;

    private final ScheduledJobCoordinator immediateCoordinator = (jobName, action) -> {
        action.run();
        return true;
    };

    @Test
    void runOutcomeEvaluationShouldWriteDirectionalOutcomes() {
        ModelProperties properties = new ModelProperties();
        properties.setEnabled(true);
        properties.setSymbols(List.of("BTC-USDT"));
        properties.setOutcomeEvalIntervalMs(300000);
        properties.getOutcome().setEnabled(true);
        properties.getOutcome().setLookbackHours(6);
        properties.getOutcome().setBatchLimit(50);
        properties.getOutcome().setHorizonMinutes(List.of(5));
        properties.getOutcome().setNeutralThresholdBps(8.0);

        SignalOutcomeEvaluationScheduler scheduler = new SignalOutcomeEvaluationScheduler(
                featureModelRepository,
                clickHouseRepository,
                properties,
                immediateCoordinator);

        LocalDateTime now = DateTimeUtil.nowUtc().withSecond(0).withNano(0);
        LocalDateTime buyTs = now.minusMinutes(20);
        LocalDateTime sellTs = now.minusMinutes(10);
        when(featureModelRepository.querySignalsForOutcomeEvaluation(eq(List.of("BTC-USDT")), any(), any(), eq(50), eq(List.of(5))))
                .thenReturn(List.of(
                        Map.of("model_version", "v1", "feature_version", "technical-5m",
                                "std_symbol", "BTC-USDT", "timeframe", "5m", "ts", buyTs,
                                "model_name", "stat-v1", "signal", "BUY", "score", new BigDecimal("0.81")),
                        Map.of("model_version", "v2", "feature_version", "technical-5m",
                                "std_symbol", "BTC-USDT", "timeframe", "5m", "ts", sellTs,
                                "model_name", "stat-v1", "signal", "SELL", "score", new BigDecimal("0.24"))));
        when(clickHouseRepository.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), eq(buyTs), eq(sellTs.plusMinutes(5)), isNull()))
                .thenReturn(buildOutcomeKlines(buyTs, sellTs));
        when(featureModelRepository.existsSignalOutcome(any(), eq("5m"), any(), any(), eq(5), any(), eq("technical-5m"))).thenReturn(false);

        scheduler.runOutcomeEvaluationInternal();

        ArgumentCaptor<List<ModelSignalOutcomeRecord>> captor = listCaptor();
        verify(featureModelRepository).insertSignalOutcomeEvaluations(captor.capture());
        List<ModelSignalOutcomeRecord> outcomes = captor.getValue();
        assertEquals(2, outcomes.size());

        ModelSignalOutcomeRecord buyOutcome = outcomes.stream()
                .filter(item -> "BUY".equals(item.signal()))
                .findFirst()
                .orElseThrow();
        assertEquals("HIT", buyOutcome.outcome());
        assertEquals("5m", buyOutcome.timeframe());
        assertEquals("v1", buyOutcome.modelVersion());
        assertEquals("technical-5m", buyOutcome.featureVersion());
        assertTrue(buyOutcome.returnBps().compareTo(BigDecimal.ZERO) > 0);
        assertEquals(0, buyOutcome.returnBps().compareTo(buyOutcome.alignedReturnBps()));
        assertEquals(0, buyOutcome.maxAdverseExcursionBps().compareTo(new BigDecimal("0.0000")));

        ModelSignalOutcomeRecord sellOutcome = outcomes.stream()
                .filter(item -> "SELL".equals(item.signal()))
                .findFirst()
                .orElseThrow();
        assertEquals("HIT", sellOutcome.outcome());
        assertEquals("v2", sellOutcome.modelVersion());
        assertTrue(sellOutcome.returnBps().compareTo(BigDecimal.ZERO) < 0);
        assertTrue(sellOutcome.alignedReturnBps().compareTo(BigDecimal.ZERO) > 0);
        assertEquals(0, sellOutcome.maxAdverseExcursionBps().compareTo(new BigDecimal("190.0000")));
    }

    private List<KlineData> buildOutcomeKlines(LocalDateTime buyTs, LocalDateTime sellTs) {
        List<KlineData> klines = new ArrayList<>();
        LocalDateTime cursor = buyTs;
        while (!cursor.isAfter(sellTs.plusMinutes(5))) {
            int minute = (int) java.time.Duration.between(buyTs, cursor).toMinutes();
            BigDecimal close = switch (minute) {
                case 0 -> new BigDecimal("100.00");
                case 5 -> new BigDecimal("101.20");
                case 10 -> new BigDecimal("110.00");
                case 15 -> new BigDecimal("108.10");
                default -> new BigDecimal("100.50");
            };
            BigDecimal high = minute == 12 ? new BigDecimal("112.09") : close;
            klines.add(KlineData.builder()
                    .symbol("BTC-USDT")
                    .interval("1m")
                    .openTime(cursor)
                    .closeTime(cursor.plusSeconds(59))
                    .open(close)
                    .high(high)
                    .low(close)
                    .close(close)
                    .volume(BigDecimal.ONE)
                    .quoteVolume(BigDecimal.TEN)
                    .trades(1)
                    .build());
            cursor = cursor.plusMinutes(1);
        }
        return klines;
    }
}
