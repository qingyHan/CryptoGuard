package com.crypto.flink.function;

import com.crypto.common.entity.TradeEvent;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.streaming.api.operators.KeyedProcessOperator;
import org.apache.flink.streaming.runtime.streamrecord.StreamRecord;
import org.apache.flink.streaming.util.KeyedOneInputStreamOperatorTestHarness;
import org.apache.flink.util.OutputTag;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class CompleteWindowBootstrapGuardTest {

    private static final OutputTag<TradeEvent> EXCLUDED = new OutputTag<>("bootstrap", Types.POJO(TradeEvent.class));

    @Test
    void firstPartialWindowAndEarlierLateTradesAreRetainedAsExcludedEvidencePerSymbol() throws Exception {
        try (var harness = harness(Duration.ofMinutes(1))) {
            harness.open();
            send(harness, "BTC-USDT", 75_000);
            send(harness, "BTC-USDT", 61_000);
            send(harness, "BTC-USDT", 59_000);
            send(harness, "BTC-USDT", 120_000);
            send(harness, "ETH-USDT", 120_000);
            assertEquals(1, harness.extractOutputValues().size());
            assertEquals(120_000L, harness.extractOutputValues().getFirst().getEventTime());
            assertEquals(4, harness.getSideOutput(EXCLUDED).size());
        }
    }

    @Test
    void restoredBootstrapStateDoesNotDropTheCurrentCompleteWindowAgain() throws Exception {
        org.apache.flink.runtime.checkpoint.OperatorSubtaskState snapshot;
        try (var first = harness(Duration.ofMinutes(5))) {
            first.open();
            send(first, "BTC-USDT", 120_000);
            snapshot = first.snapshot(1L, 0L);
        }
        try (var restored = harness(Duration.ofMinutes(5))) {
            restored.initializeState(snapshot);
            restored.open();
            send(restored, "BTC-USDT", 240_000);
            send(restored, "BTC-USDT", 300_000);
            assertEquals(1, restored.getSideOutput(EXCLUDED).size());
            assertEquals(300_000L, restored.extractOutputValues().getFirst().getEventTime());
        }
    }

    @Test
    void olderFirstEventCannotQualifyThePartialWindowAtColdStartup() throws Exception {
        Clock startup = Clock.fixed(Instant.ofEpochMilli(75_000), ZoneOffset.UTC);
        try (var harness = harness(Duration.ofMinutes(1), startup)) {
            harness.open();
            send(harness, "BTC-USDT", 59_000);
            send(harness, "BTC-USDT", 80_000);
            send(harness, "BTC-USDT", 120_000);
            assertEquals(2, harness.getSideOutput(EXCLUDED).size());
            assertEquals(1, harness.extractOutputValues().size());
            assertEquals(120_000L, harness.extractOutputValues().getFirst().getEventTime());
        }
    }

    @Test
    void restoredKeysKeepTheirBoundaryWhileNewKeysUseTheNewStartupBoundary() throws Exception {
        org.apache.flink.runtime.checkpoint.OperatorSubtaskState snapshot;
        try (var first = harness(Duration.ofMinutes(1), Clock.fixed(Instant.ofEpochMilli(75_000), ZoneOffset.UTC))) {
            first.open();
            send(first, "BTC-USDT", 80_000);
            snapshot = first.snapshot(1L, 0L);
        }
        try (var restored = harness(Duration.ofMinutes(1), Clock.fixed(Instant.ofEpochMilli(200_000), ZoneOffset.UTC))) {
            restored.initializeState(snapshot);
            restored.open();
            send(restored, "BTC-USDT", 190_000);
            send(restored, "ETH-USDT", 120_000);
            send(restored, "ETH-USDT", 190_000);
            send(restored, "ETH-USDT", 240_000);
            assertEquals(2, restored.getSideOutput(EXCLUDED).size());
            assertEquals(java.util.List.of("BTC-USDT", "ETH-USDT"), restored.extractOutputValues().stream().map(TradeEvent::getSymbol).toList());
        }
    }

    private static KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, TradeEvent> harness(
            Duration duration) throws Exception {
        return harness(duration, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    }

    private static KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, TradeEvent> harness(
            Duration duration, Clock clock) throws Exception {
        return new KeyedOneInputStreamOperatorTestHarness<>(new KeyedProcessOperator<>(
                new CompleteWindowBootstrapGuard<>(duration, TradeEvent::getEventTime, EXCLUDED, clock)),
                TradeEvent::getSymbol, Types.STRING);
    }

    private static void send(KeyedOneInputStreamOperatorTestHarness<String, TradeEvent, TradeEvent> harness,
            String symbol, long timestamp) throws Exception {
        harness.processElement(new StreamRecord<>(TradeEvent.builder().symbol(symbol).eventTime(timestamp).build(), timestamp));
    }
}
