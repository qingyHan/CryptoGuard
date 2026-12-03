package com.crypto.flink.job;

import com.crypto.common.dq.DqReasonCode;
import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.metrics.SimpleCounter;
import org.apache.flink.runtime.checkpoint.OperatorSubtaskState;
import org.apache.flink.streaming.api.operators.KeyedProcessOperator;
import org.apache.flink.streaming.api.operators.ProcessOperator;
import org.apache.flink.streaming.api.watermark.Watermark;
import org.apache.flink.streaming.runtime.streamrecord.StreamRecord;
import org.apache.flink.streaming.util.KeyedOneInputStreamOperatorTestHarness;
import org.apache.flink.streaming.util.OneInputStreamOperatorTestHarness;
import org.apache.flink.util.OutputTag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DwdEtlJobTest {

    @Test
    void classifyForQuarantineShouldPassHealthyTrade() {
        TradeEvent event = validTradeEvent()
                .dqScore(new BigDecimal("0.91"))
                .build();

        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(event);

        assertNull(rejected);
    }

    @Test
    void aCollectorScoredTradeThatIsLateButNotStaleStillReachesDwd() {
        // 审查 R-05（用户决定）：N-15 起采集侧分数随延迟连续下降，0.42 约为延迟 50 秒。此前用例断言它被隔离——
        // 那时采集侧分数最低 0.7，0.42 只能是人为构造；按新曲线它是迟到但仍有效的成交，应进 K 线，只在融合价里降权。
        TradeEvent event = validTradeEvent()
                .latencyMs(50_000L)
                .dqScore(new BigDecimal("0.42"))
                .build();

        assertNull(DwdEtlJob.classifyForQuarantine(event));
        assertEquals(new BigDecimal("0.42"), event.getDqScore());
    }

    @Test
    void classifyForQuarantineShouldRejectAStaleCollectorScoredTrade() {
        // 采集侧分数为 0：延迟达到 120 秒（或数据无效），已不能当作实时成交
        TradeEvent event = validTradeEvent()
                .latencyMs(130_000L)
                .dqScore(new BigDecimal("0.0000"))
                .build();

        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(event);

        assertNotNull(rejected);
        assertEquals("LOW_DQ_SCORE", rejected.getReasonCode());
        assertEquals("BTC-USDT", rejected.getStdSymbol());
        assertTrue(rejected.getReasonDetail().contains("stale"));
    }

    @Test
    void classifyForQuarantineShouldBackfillMissingDqScoreForValidTrade() {
        TradeEvent event = validTradeEvent()
                .dqScore(null)
                .build();

        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(event);

        assertNull(rejected);
        assertEquals(new BigDecimal("0.8500"), event.getDqScore());
    }

    @Test
    void classifyForQuarantineShouldRejectSevereLatencyWhenDqScoreIsMissing() {
        TradeEvent event = validTradeEvent()
                .latencyMs(2_500L)
                .dqScore(null)
                .build();

        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(event);

        assertNotNull(rejected);
        assertEquals("LOW_DQ_SCORE", rejected.getReasonCode());
        // N-15：补算罚分为采集罚分的两倍（2.5s → 0.3059 × 2），不再是阶梯的 0.60
        assertEquals(new BigDecimal("0.3941"), event.getDqScore());
    }

    @Test
    void classifyForQuarantineShouldRejectInvalidPrice() {
        TradeEvent event = validTradeEvent()
                .price(BigDecimal.ZERO)
                .dqScore(new BigDecimal("0.88"))
                .build();

        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(event);

        assertNotNull(rejected);
        assertEquals("INVALID_PRICE", rejected.getReasonCode());
        assertEquals("price is null or <= 0", rejected.getReasonDetail());
    }

    @Test
    void classifyForQuarantineShouldRejectBlankSymbol() {
        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(
                validTradeEvent().symbol("  ").dqScore(new BigDecimal("0.88")).build());

        assertNotNull(rejected);
        assertEquals("INVALID_SYMBOL", rejected.getReasonCode());
        assertEquals("symbol is blank", rejected.getReasonDetail());
    }

    @Test
    void classifyForQuarantineShouldRejectNegativeLatency() {
        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(
                validTradeEvent().latencyMs(-1L).dqScore(new BigDecimal("0.88")).build());

        assertNotNull(rejected);
        assertEquals("INVALID_LATENCY", rejected.getReasonCode());
    }

    @Test
    void classifyForQuarantineShouldRejectLatencyThatCannotFitClickHouseUInt32() {
        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(
                validTradeEvent().latencyMs(0x1_0000_0000L).dqScore(new BigDecimal("0.88")).build());

        assertNotNull(rejected);
        assertEquals("INVALID_LATENCY", rejected.getReasonCode());
    }

    @Test
    void classifyForQuarantineShouldRejectOutOfRangeDqScore() {
        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(
                validTradeEvent().dqScore(new BigDecimal("1.01")).build());

        assertNotNull(rejected);
        assertEquals("INVALID_DQ_SCORE", rejected.getReasonCode());
        assertEquals("dqScore must be within [0,1]", rejected.getReasonDetail());
    }

    @Test
    void classifyForQuarantineShouldRejectClickHouseDecimalOverflow() {
        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(
                validTradeEvent().price(new BigDecimal("10000000000")).dqScore(new BigDecimal("0.88")).build());

        assertNotNull(rejected);
        assertEquals("INVALID_DECIMAL_RANGE", rejected.getReasonCode());
    }

    @Test
    void temporalFieldsMustFitTheCanonicalTradeRangeBeforePublication() {
        long firstSupported = Instant.parse("2000-01-01T00:00:00Z").toEpochMilli();
        TradeEvent unsupportedEventTime = validTradeEvent().eventTime(firstSupported - 1).build();
        TradeEvent unsupportedTradeTime = validTradeEvent().tradeTime(firstSupported - 1).build();

        assertEquals(DqReasonCode.INVALID_EVENT_TIME.wireCode(),
                DwdEtlJob.classifyForQuarantine(unsupportedEventTime).getReasonCode());
        assertEquals(DqReasonCode.INVALID_TRADE_TIME.wireCode(),
                DwdEtlJob.classifyForQuarantine(unsupportedTradeTime).getReasonCode());
        assertNull(DwdEtlJob.classifyForQuarantine(
                validTradeEvent().eventTime(firstSupported).tradeTime(firstSupported).build()));
    }

    @Test
    void quarantinePreservesAnUnstorableSourceTimeInTheRawEvidence() {
        long tooLate = Instant.parse("2106-02-07T06:28:16Z").toEpochMilli();
        TradeEvent outOfRangeEvent = validTradeEvent().eventTime(tooLate).build();
        TradeEvent outOfRangeIngest = validTradeEvent().ingestTime(tooLate).build();

        DqRejectedTradeEvent rejectedEvent = DwdEtlJob.classifyForQuarantine(outOfRangeEvent);
        assertEquals(DqReasonCode.INVALID_EVENT_TIME.wireCode(), rejectedEvent.getReasonCode());
        assertEquals(rejectedEvent.getQuarantinedAt(), rejectedEvent.getEventTime());
        TradeEvent raw = JsonUtil.fromJsonOrThrow(rejectedEvent.getRawEventJson(), TradeEvent.class);
        assertEquals(tooLate, raw.getEventTime());

        DqRejectedTradeEvent rejectedIngest = DwdEtlJob.classifyForQuarantine(outOfRangeIngest);
        assertEquals(DqReasonCode.INVALID_EVENT_TIME.wireCode(), rejectedIngest.getReasonCode());
        assertEquals(outOfRangeIngest.getEventTime(), rejectedIngest.getEventTime());
    }

    @Test
    void quoteOverflowAfterRoundingMustBeQuarantinedBeforePublication() {
        TradeEvent trade = validTradeEvent()
                .price(new BigDecimal("2000000000"))
                .quantity(new BigDecimal("499.999999995"))
                .build();

        assertEquals(DqReasonCode.INVALID_DECIMAL_RANGE.wireCode(),
                DwdEtlJob.classifyForQuarantine(trade).getReasonCode());
    }

    @Test
    void classifyForQuarantineShouldRoundClickHouseDecimalScaleOverflow() {
        DqRejectedTradeEvent rejected = DwdEtlJob.classifyForQuarantine(
                validTradeEvent().price(new BigDecimal("65000.123456789")).dqScore(new BigDecimal("0.88")).build());

        assertNull(rejected);
    }

    @Test
    void qualityGateMetricsShouldExposeAcceptedQuarantinedDroppedAndReasonCounts() {
        Map<String, SimpleCounter> reasonCounters = new java.util.LinkedHashMap<>();
        DwdEtlJob.DqQualityGateMetrics metrics = new DwdEtlJob.DqQualityGateMetrics(
                new SimpleCounter(),
                new SimpleCounter(),
                new SimpleCounter(),
                new SimpleCounter(),
                new SimpleCounter(),
                reason -> reasonCounters.computeIfAbsent(reason, ignored -> new SimpleCounter()));

        DqRejectedTradeEvent lowDq = DqRejectedTradeEvent.builder()
                .reasonCode("LOW_DQ_SCORE")
                .build();
        DqRejectedTradeEvent invalidPrice = DqRejectedTradeEvent.builder()
                .reasonCode("INVALID_PRICE")
                .build();

        metrics.recordInput();
        metrics.recordAccepted();
        metrics.recordInput();
        metrics.recordQuarantined(lowDq);
        metrics.recordInput();
        metrics.recordQuarantined(invalidPrice);
        metrics.recordNullDropped();

        DwdEtlJob.DqQualityGateMetrics.Snapshot snapshot = metrics.snapshot();
        assertEquals(3, snapshot.inputTotal());
        assertEquals(1, snapshot.passedTotal());
        assertEquals(2, snapshot.quarantinedTotal());
        assertEquals(1, snapshot.nullDroppedTotal());
        assertEquals(0, snapshot.lateEventTotal());
        assertEquals(1, snapshot.quarantineReasonCounts().get("LOW_DQ_SCORE"));
        assertEquals(1, snapshot.quarantineReasonCounts().get("INVALID_PRICE"));
    }

    @Test
    void tradeQualityGateShouldCountLateEventsAgainstCurrentWatermark() throws Exception {
        DwdEtlJob.DqQualityGateMetrics metrics = new DwdEtlJob.DqQualityGateMetrics(
                new SimpleCounter(),
                new SimpleCounter(),
                new SimpleCounter(),
                new SimpleCounter(),
                new SimpleCounter(),
                ignored -> new SimpleCounter());
        OutputTag<DqRejectedTradeEvent> quarantineTag =
                new OutputTag<>("dq-quarantine-events", Types.POJO(DqRejectedTradeEvent.class));
        DwdEtlJob.TradeQualityGate gate = new DwdEtlJob.TradeQualityGate(quarantineTag, metrics);
        ProcessOperator<TradeEvent, TradeEvent> operator = new ProcessOperator<>(gate);
        OneInputStreamOperatorTestHarness<TradeEvent, TradeEvent> harness =
                new OneInputStreamOperatorTestHarness<>(operator);
        harness.open();
        try {
            harness.processWatermark(new Watermark(1710000001000L));
            TradeEvent lateEvent = validTradeEvent()
                    .eventTime(1710000000000L)
                    .tradeTime(1710000000000L)
                    .dqScore(new BigDecimal("0.91"))
                    .build();

            harness.processElement(lateEvent, lateEvent.getEventTime());

            List<TradeEvent> output = extractTradeEvents(harness.getOutput());
            DwdEtlJob.DqQualityGateMetrics.Snapshot snapshot = metrics.snapshot();

            assertEquals(1, output.size());
            assertEquals(1, snapshot.inputTotal());
            assertEquals(1, snapshot.passedTotal());
            assertEquals(0, snapshot.quarantinedTotal());
            assertEquals(0, snapshot.nullDroppedTotal());
            assertEquals(1, snapshot.lateEventTotal());
        } finally {
            harness.close();
        }
    }

    @Test
    void tradeDeduplicatorShouldCountDuplicateDrops() throws Exception {
        DwdEtlJob.DeduplicationMetrics metrics = new DwdEtlJob.DeduplicationMetrics(
                new SimpleCounter(),
                new SimpleCounter(),
                new SimpleCounter());
        DwdEtlJob.TradeDeduplicator deduplicator = new DwdEtlJob.TradeDeduplicator(metrics);
        KeyedProcessOperator<String, TradeEvent, TradeEvent> operator = new KeyedProcessOperator<>(deduplicator);
        KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, TradeEvent> harness =
                new KeyedOneInputStreamOperatorTestHarness<>(
                        operator,
                        DwdEtlJob::deduplicationKey,
                        Types.STRING);
        harness.open();
        try {
            TradeEvent first = validTradeEvent().dqScore(new BigDecimal("0.91")).build();
            TradeEvent duplicate = validTradeEvent()
                    .dqScore(new BigDecimal("0.92"))
                    .price(new BigDecimal("65001.00"))
                    .build();

            harness.processElement(first, first.getEventTime());
            harness.processElement(duplicate, duplicate.getEventTime() + 1L);

            List<TradeEvent> output = extractTradeEvents(harness.getOutput());
            DwdEtlJob.DeduplicationMetrics.Snapshot snapshot = metrics.snapshot();

            assertEquals(1, output.size());
            assertEquals(new BigDecimal("65000.12"), output.get(0).getPrice());
            assertEquals(2, snapshot.inputTotal());
            assertEquals(1, snapshot.passedTotal());
            assertEquals(1, snapshot.duplicateDroppedTotal());
        } finally {
            harness.close();
        }
    }

    @Test
    void tradeDeduplicatorShouldKeepSameTradeIdFromDifferentExchanges() throws Exception {
        DwdEtlJob.DeduplicationMetrics metrics = new DwdEtlJob.DeduplicationMetrics(
                new SimpleCounter(),
                new SimpleCounter(),
                new SimpleCounter());
        KeyedProcessOperator<String, TradeEvent, TradeEvent> operator =
                new KeyedProcessOperator<>(new DwdEtlJob.TradeDeduplicator(metrics));
        KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, TradeEvent> harness =
                new KeyedOneInputStreamOperatorTestHarness<>(
                        operator,
                        DwdEtlJob::deduplicationKey,
                        Types.STRING);
        harness.open();
        try {
            TradeEvent okx = validTradeEvent().sourceExchange("OKX").build();
            TradeEvent binance = validTradeEvent().sourceExchange("Binance").build();

            harness.processElement(okx, okx.getEventTime());
            harness.processElement(binance, binance.getEventTime());

            List<TradeEvent> output = extractTradeEvents(harness.getOutput());
            DwdEtlJob.DeduplicationMetrics.Snapshot snapshot = metrics.snapshot();

            assertEquals(2, output.size());
            assertEquals(2, snapshot.passedTotal());
            assertEquals(0, snapshot.duplicateDroppedTotal());
        } finally {
            harness.close();
        }
    }

    @Test
    void tradeDeduplicatorShouldFollowCanonicalIdentityAcrossSymbolMappingsAndFallbackOrders() throws Exception {
        TradeEvent first = validTradeEvent().build();
        TradeEvent remappedReplay = validTradeEvent().symbol("BTC-USDC").build();
        TradeEvent otherInstrument = validTradeEvent().sourceSymbol("BTC-USDT-SWAP").build();
        TradeEvent firstOrder = validTradeEvent().tradeId(null).buyerOrderId(1001L).build();
        TradeEvent otherOrder = validTradeEvent().tradeId(null).buyerOrderId(1002L).build();
        TradeEvent delayedReplay = validTradeEvent().tradeId(null).buyerOrderId(1001L)
                .eventTime(1710000000001L).build();
        List<TradeEvent> inputs = List.of(first, remappedReplay, otherInstrument,
                firstOrder, otherOrder, delayedReplay);
        inputs.forEach(TradeEvent::ensureCanonicalMetadata);

        DwdEtlJob.DeduplicationMetrics metrics = new DwdEtlJob.DeduplicationMetrics(
                new SimpleCounter(), new SimpleCounter(), new SimpleCounter());
        var operator = new KeyedProcessOperator<>(new DwdEtlJob.TradeDeduplicator(metrics));
        OperatorSubtaskState snapshot;
        try (var harness = new KeyedOneInputStreamOperatorTestHarness<>(
                operator, DwdEtlJob::deduplicationKey, Types.STRING)) {
            harness.open();
            for (TradeEvent event : inputs) {
                harness.processElement(event, event.getEventTime());
            }

            assertEquals(List.of(first.getEventId(), otherInstrument.getEventId(),
                            firstOrder.getEventId(), otherOrder.getEventId()),
                    extractTradeEvents(harness.getOutput()).stream().map(TradeEvent::getEventId).toList());
            assertEquals(6, metrics.snapshot().inputTotal());
            assertEquals(4, metrics.snapshot().passedTotal());
            assertEquals(2, metrics.snapshot().duplicateDroppedTotal());
            snapshot = harness.snapshot(1L, 1L);
        }

        var restoredOperator = new KeyedProcessOperator<>(
                new DwdEtlJob.TradeDeduplicator(java.time.Duration.ofHours(48)));
        try (var restored = new KeyedOneInputStreamOperatorTestHarness<>(
                restoredOperator, DwdEtlJob::deduplicationKey, Types.STRING)) {
            restored.initializeState(snapshot);
            restored.open();
            for (TradeEvent event : inputs) {
                restored.processElement(event, event.getEventTime());
            }
            assertTrue(extractTradeEvents(restored.getOutput()).isEmpty());
        }
    }

    @Test
    void legacyDeduplicationSnapshotDoesNotPretendToContainEventIdentityKeys() throws Exception {
        TradeEvent first = validTradeEvent().build();
        TradeEvent otherInstrument = validTradeEvent().sourceSymbol("BTC-USDT-SWAP").build();
        first.ensureCanonicalMetadata();
        otherInstrument.ensureCanonicalMetadata();
        OperatorSubtaskState legacySnapshot;
        var oldOperator = new KeyedProcessOperator<>(
                new DwdEtlJob.TradeDeduplicator(java.time.Duration.ofHours(48)));
        try (var old = new KeyedOneInputStreamOperatorTestHarness<>(oldOperator,
                event -> "OKX|BTC-USDT|id:" + event.getTradeId(), Types.STRING)) {
            old.open();
            old.processElement(first, first.getEventTime());
            legacySnapshot = old.snapshot(1L, 1L);
        }

        var newOperator = new KeyedProcessOperator<>(
                new DwdEtlJob.TradeDeduplicator(java.time.Duration.ofHours(48)));
        try (var restored = new KeyedOneInputStreamOperatorTestHarness<>(
                newOperator, DwdEtlJob::deduplicationKey, Types.STRING)) {
            restored.initializeState(legacySnapshot);
            restored.open();
            restored.processElement(first, first.getEventTime());
            restored.processElement(first, first.getEventTime());
            restored.processElement(otherInstrument, otherInstrument.getEventTime());

            assertEquals(List.of(first.getEventId(), otherInstrument.getEventId()),
                    extractTradeEvents(restored.getOutput()).stream().map(TradeEvent::getEventId).toList());
        }
    }

    @Test
    void syntheticDeduplicationKeyShouldNormalizeExchangeAndDecimals() {
        TradeEvent first = validTradeEvent()
                .sourceExchange(" okx ")
                .tradeId(null)
                .price(new BigDecimal("65000.1200"))
                .quantity(new BigDecimal("0.0500"))
                .build();
        TradeEvent sameBusinessTrade = validTradeEvent()
                .sourceExchange("OKX")
                .tradeId(null)
                .price(new BigDecimal("65000.12"))
                .quantity(new BigDecimal("0.05"))
                .build();

        assertEquals(
                DwdEtlJob.deduplicationKey(first),
                DwdEtlJob.deduplicationKey(sameBusinessTrade));
    }

    @Test
    void nonNumericSourceTradeIdsKeepDistinctTradesApart() {
        // C-02：Bybit 成交编号非数字（tradeId 为空、sourceTradeId 有值）。同毫秒同价同量同向的两笔不同成交
        // 曾落到同一个合成键，第二笔被当作重复丢弃。
        TradeEvent first = validTradeEvent().sourceExchange("BYBIT").tradeId(null).sourceTradeId("a1b2-0001").build();
        TradeEvent second = validTradeEvent().sourceExchange("BYBIT").tradeId(null).sourceTradeId("a1b2-0002").build();
        TradeEvent replayOfFirst = validTradeEvent().sourceExchange("bybit ").tradeId(null).sourceTradeId(" a1b2-0001").build();

        assertNotEquals(DwdEtlJob.deduplicationKey(first), DwdEtlJob.deduplicationKey(second));
        assertEquals(DwdEtlJob.deduplicationKey(first), DwdEtlJob.deduplicationKey(replayOfFirst));
    }

    private List<TradeEvent> extractTradeEvents(ConcurrentLinkedQueue<Object> output) {
        return output.stream()
                .filter(StreamRecord.class::isInstance)
                .map(StreamRecord.class::cast)
                .map(record -> (TradeEvent) record.getValue())
                .toList();
    }

    private TradeEvent.TradeEventBuilder validTradeEvent() {
        return TradeEvent.builder()
                .symbol("BTC-USDT")
                .sourceExchange("OKX")
                .sourceSymbol("BTC-USDT")
                .tradeId(1001L)
                .eventTime(1710000000000L)
                .tradeTime(1710000000000L)
                .price(new BigDecimal("65000.12"))
                .quantity(new BigDecimal("0.0500"))
                .isBuyerMaker(Boolean.FALSE)
                .latencyMs(120L);
    }
}
