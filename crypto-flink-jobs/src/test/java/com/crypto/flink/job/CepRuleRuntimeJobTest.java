package com.crypto.flink.job;

import com.crypto.common.entity.KlineData;
import com.crypto.common.cep.CepRuleDefinition;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.flink.cep.CepKlineEvent;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.java.typeutils.PojoTypeInfo;
import org.apache.flink.cep.pattern.Pattern;
import org.apache.flink.streaming.api.operators.KeyedProcessOperator;
import org.apache.flink.streaming.api.watermark.Watermark;
import org.apache.flink.streaming.runtime.streamrecord.StreamRecord;
import org.apache.flink.streaming.util.KeyedOneInputStreamOperatorTestHarness;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CepRuleRuntimeJobTest {

    @Test
    void cepStateEventShouldUseExplicitPojoSerializer() {
        assertTrue(TypeInformation.of(CepKlineEvent.class) instanceof PojoTypeInfo<?>);
    }

    @Test
    void previousVolumeEnricherShouldUseEventOrderAndIgnoreLateStateMutation() throws Exception {
        KeyedProcessOperator<String, KlineData, CepKlineEvent> operator =
                new KeyedProcessOperator<>(new CepRuleRuntimeJob.PreviousVolumeEnricher());
        try (KeyedOneInputStreamOperatorTestHarness<String, KlineData, CepKlineEvent> harness =
                new KeyedOneInputStreamOperatorTestHarness<>(
                        operator, KlineData::getSymbol, Types.STRING)) {
            harness.open();
            KlineData later = kline("2026-08-20T10:01:59", "20");
            KlineData earlier = kline("2026-08-20T10:00:59", "10");
            harness.processElement(later, timestamp(later));
            harness.processElement(earlier, timestamp(earlier));
            harness.processWatermark(new Watermark(timestamp(later)));

            List<? extends CepKlineEvent> ordered = harness.extractOutputStreamRecords().stream()
                    .map(StreamRecord::getValue)
                    .toList();
            assertEquals(2, ordered.size());
            assertEquals(new BigDecimal("10"), ordered.get(0).kline().getVolume());
            assertEquals(new BigDecimal("10"), ordered.get(1).previousVolume());

            KlineData late = kline("2026-08-20T09:59:59", "999");
            harness.processElement(late, timestamp(late));
            KlineData next = kline("2026-08-20T10:02:59", "30");
            harness.processElement(next, timestamp(next));
            harness.processWatermark(new Watermark(timestamp(next)));
            List<? extends CepKlineEvent> all = harness.extractOutputStreamRecords().stream()
                    .map(StreamRecord::getValue)
                    .toList();
            assertEquals(new BigDecimal("20"), all.getLast().previousVolume());
        }
    }

    @Test
    void previousVolumeEnricherShouldKeepLatestVersionForSameEventTime() throws Exception {
        KeyedProcessOperator<String, KlineData, CepKlineEvent> operator =
                new KeyedProcessOperator<>(new CepRuleRuntimeJob.PreviousVolumeEnricher());
        try (KeyedOneInputStreamOperatorTestHarness<String, KlineData, CepKlineEvent> harness =
                     new KeyedOneInputStreamOperatorTestHarness<>(
                             operator, KlineData::getSymbol, Types.STRING)) {
            harness.open();
            KlineData oldSnapshot = kline("2026-08-20T10:01:59", "10");
            oldSnapshot.setInsertTime(LocalDateTime.parse("2026-08-20T10:02:00"));
            KlineData newSnapshot = kline("2026-08-20T10:01:59", "20");
            newSnapshot.setInsertTime(LocalDateTime.parse("2026-08-20T10:03:00"));
            long eventTime = timestamp(oldSnapshot);

            harness.processElement(oldSnapshot, eventTime);
            harness.processElement(newSnapshot, eventTime);
            harness.processWatermark(new Watermark(eventTime));

            List<? extends CepKlineEvent> output = harness.extractOutputStreamRecords().stream()
                    .map(StreamRecord::getValue)
                    .toList();
            assertEquals(1, output.size());
            assertEquals(new BigDecimal("20"), output.getFirst().kline().getVolume());
        }
    }

    @Test
    void buildPatternShouldProduceRealTwoStepFlinkCepNfaDefinition() {
        CepRuleDefinition rule = CepRuleDefinition.parse("""
                {"ruleId":"rule-1","ruleVersion":"v1","ruleName":"two-step","symbol":"BTCUSDT",
                 "windowSizeMinutes":5,"steps":[
                   {"patternName":"first","conditionType":"PRICE_ABOVE","operator":"GREATER_THAN","value":"60000"},
                   {"patternName":"second","conditionType":"VOLUME_ANOMALY","operator":"GREATER_THAN_OR_EQUAL","value":"3"}
                 ]}
                """);

        Pattern<CepKlineEvent, ?> tail = CepRuleRuntimeJob.buildPattern(rule);

        assertEquals("second", tail.getName());
        assertEquals("first", tail.getPrevious().getName());
        assertEquals(Duration.ofMinutes(5), tail.getWindowSize().orElseThrow());
        assertTrue(tail.getCondition() instanceof com.crypto.flink.cep.CepRuleCondition);
    }

    @Test
    void runtimeScopeShouldRejectOtherKlineIntervals() {
        CepRuleDefinition rule = CepRuleDefinition.parse("""
                {"ruleName":"one-minute-volume","symbol":"BTCUSDT","interval":"1m",
                 "windowSizeMinutes":5,"steps":[
                   {"patternName":"current","conditionType":"VOLUME_ANOMALY",
                    "operator":"GREATER_THAN_OR_EQUAL","value":"3"}
                 ]}
                """);
        KlineData oneMinute = kline("2026-08-20T10:01:59", "20");
        KlineData fiveMinute = kline("2026-08-20T10:04:59", "20");
        fiveMinute.setInterval("5m");

        assertTrue(CepRuleRuntimeJob.matchesRuleScope(oneMinute, rule));
        assertFalse(CepRuleRuntimeJob.matchesRuleScope(fiveMinute, rule));
    }

    private static KlineData kline(String closeTime, String volume) {
        LocalDateTime close = LocalDateTime.parse(closeTime);
        return KlineData.builder()
                .symbol("BTC-USDT")
                .interval("1m")
                .openTime(close.minusSeconds(59))
                .closeTime(close)
                .open(BigDecimal.ONE)
                .high(BigDecimal.ONE)
                .low(BigDecimal.ONE)
                .close(BigDecimal.ONE)
                .volume(new BigDecimal(volume))
                .trades(1)
                .build();
    }

    private static long timestamp(KlineData kline) {
        return DateTimeUtil.utcDateTimeToInstant(kline.getCloseTime()).toEpochMilli();
    }
}
