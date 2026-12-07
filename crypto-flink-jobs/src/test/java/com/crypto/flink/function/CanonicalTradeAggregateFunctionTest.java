package com.crypto.flink.function;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.lineage.SourcePosition;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class CanonicalTradeAggregateFunctionTest {

    private final CanonicalTradeAggregateFunction aggregate = new CanonicalTradeAggregateFunction();

    @Test
    void checkpointReplayKeepsTheSameRevisionAndDoesNotRecountTrades() throws Exception {
        var first = trade("BTC-USDT", 40, 1, "100");
        var next = trade("BTC-USDT", 41, 2, "110");
        var checkpoint = aggregate.add(first, aggregate.createAccumulator());
        var restored = restore(checkpoint);
        var complete = aggregate.getResult(aggregate.add(next, checkpoint));
        aggregate.add(first, restored);
        aggregate.add(next, restored);
        var replay = aggregate.getResult(restored);
        assertEquals(42L, replay.getSourceVersion());
        assertEquals(complete, replay);
        assertEquals(2, replay.getTrades());
        assertEquals(new BigDecimal("2"), replay.getVolume());
        assertEquals(new BigDecimal("210"), replay.getQuoteVolume());
    }

    @Test
    void anotherSymbolCannotRaiseAnOldBarsRevision() {
        var ada = aggregate.add(trade("ADA-USDT", 9000, 1, "2"), aggregate.createAccumulator());
        var btc = aggregate.add(trade("BTC-USDT", 50, 2, "100"), aggregate.createAccumulator());
        assertEquals(9001L, aggregate.getResult(ada).getSourceVersion());
        assertEquals(51L, aggregate.getResult(btc).getSourceVersion());
    }

    @Test
    void sourceOrderVersionsOutOfOrderEventTimesWithoutChangingOhlcRules() {
        var later = trade("BTC-USDT", 40, 1, "110");
        later.setEventTime(later.getEventTime() + 1000);
        var earlier = trade("BTC-USDT", 41, 2, "100");
        var state = aggregate.add(later, aggregate.createAccumulator());
        var result = aggregate.getResult(aggregate.add(earlier, state));
        assertEquals(42L, result.getSourceVersion());
        assertEquals(new BigDecimal("100"), result.getOpen());
        assertEquals(new BigDecimal("110"), result.getClose());
    }

    @Test
    void repeatedBusinessEventAtANewOffsetAdvancesEvidenceWithoutDoubleCounting() {
        var state = aggregate.add(trade("BTC-USDT", 40, 1, "100"), aggregate.createAccumulator());
        var result = aggregate.getResult(aggregate.add(trade("BTC-USDT", 45, 1, "100"), state));
        assertEquals(46L, result.getSourceVersion());
        assertEquals(1, result.getTrades());
        assertEquals(BigDecimal.ONE, result.getVolume());
    }

    @Test
    void invalidMetadataAndCrossPartitionInputsFailBeforeAggregation() {
        var missing = trade("BTC-USDT", 40, 1, "100");
        missing.setSourcePosition(null);
        assertThrows(IllegalArgumentException.class, () -> aggregate.add(missing, aggregate.createAccumulator()));
        var state = aggregate.add(trade("BTC-USDT", 40, 1, "100"), aggregate.createAccumulator());
        var other = trade("BTC-USDT", 41, 2, "100");
        var position = other.getSourcePosition();
        position.setPartition(1);
        other.setSourcePosition(position);
        assertThrows(IllegalStateException.class, () -> aggregate.add(other, state));
        assertEquals(1, aggregate.getResult(state).getTrades());
    }

    @Test
    void disjointMergesPreserveRevisionButOverlappingEventsAreRejected() {
        var left = aggregate.add(trade("BTC-USDT", 40, 1, "100"), aggregate.createAccumulator());
        var right = aggregate.add(trade("BTC-USDT", 41, 2, "110"), aggregate.createAccumulator());
        var result = aggregate.getResult(aggregate.merge(left, right));
        assertEquals(42L, result.getSourceVersion());
        assertEquals(2, result.getTrades());
        var repeated = aggregate.add(trade("BTC-USDT", 45, 1, "100"), aggregate.createAccumulator());
        assertThrows(IllegalStateException.class, () -> aggregate.merge(left, repeated));
    }

    private static TradeEvent trade(String symbol, long offset, long tradeId, String price) {
        return TradeEvent.builder().sourceExchange("binance").sourceSymbol(symbol).symbol(symbol)
                .price(new BigDecimal(price)).quantity(BigDecimal.ONE).tradeId(tradeId)
                .eventTime(1_795_896_000_000L).tradeTime(1_795_896_000_000L)
                .sourcePosition(new SourcePosition("dwd-trades", 0, offset, null)).build();
    }

    private static CanonicalTradeAggregateFunction.Accumulator restore(
            CanonicalTradeAggregateFunction.Accumulator state) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var output = new ObjectOutputStream(bytes)) { output.writeObject(state); }
        try (var input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (CanonicalTradeAggregateFunction.Accumulator) input.readObject();
        }
    }
}
