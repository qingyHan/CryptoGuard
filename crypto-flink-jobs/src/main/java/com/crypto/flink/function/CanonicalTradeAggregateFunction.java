package com.crypto.flink.function;

import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.lineage.SourcePosition;
import com.crypto.common.lineage.SourceRevision;
import org.apache.flink.api.common.functions.AggregateFunction;

import java.io.Serializable;
import java.util.Collections;
import java.util.Objects;

/** 在成交聚合中保留重放稳定的来源修订。 */
public final class CanonicalTradeAggregateFunction
        implements AggregateFunction<TradeEvent, CanonicalTradeAggregateFunction.Accumulator, KlineData> {

    private static final long serialVersionUID = 1L;
    private final TradeToKlineAggregateFunction delegate = new TradeToKlineAggregateFunction();

    public static class Accumulator implements Serializable {
        private static final long serialVersionUID = 1L;
        public KlineAccumulator measurements = new KlineAccumulator();
        public String topic;
        public int partition;
        public long maximumOffset = -1;
    }

    @Override
    public Accumulator createAccumulator() {
        return new Accumulator();
    }

    @Override
    public Accumulator add(TradeEvent trade, Accumulator accumulator) {
        if (trade == null || !trade.isValid() || trade.getSourcePosition() == null) {
            throw new IllegalArgumentException("Canonical aggregation requires a validated source trade");
        }
        SourcePosition position = trade.getSourcePosition();
        SourceRevision.fromKafkaOffset(position.getOffset());
        if (position.getTopic() == null || position.getTopic().isBlank() || position.getPartition() < 0) {
            throw new IllegalArgumentException("Canonical aggregation requires source coordinates");
        }
        if (accumulator.maximumOffset >= 0 && (!Objects.equals(accumulator.topic, position.getTopic())
                || accumulator.partition != position.getPartition()
                || !Objects.equals(accumulator.measurements.symbol, trade.getSymbol()))) {
            throw new IllegalStateException("Candle inputs crossed their bound source partition");
        }
        if (position.getOffset() <= accumulator.maximumOffset) {
            return accumulator;
        }
        accumulator.topic = position.getTopic();
        accumulator.partition = position.getPartition();
        accumulator.measurements = delegate.add(trade, accumulator.measurements);
        accumulator.maximumOffset = position.getOffset();
        return accumulator;
    }

    @Override
    public KlineData getResult(Accumulator accumulator) {
        KlineData result = delegate.getResult(accumulator.measurements);
        result.setSourceVersion(SourceRevision.fromKafkaOffset(accumulator.maximumOffset));
        return result;
    }

    @Override
    public Accumulator merge(Accumulator left, Accumulator right) {
        if (left.maximumOffset < 0) return right;
        if (right.maximumOffset < 0) return left;
        if (!Objects.equals(left.topic, right.topic) || left.partition != right.partition
                || !Objects.equals(left.measurements.symbol, right.measurements.symbol)
                || !Collections.disjoint(left.measurements.countedEventIds, right.measurements.countedEventIds)) {
            throw new IllegalStateException("Canonical candle accumulators must have disjoint source trades");
        }
        Accumulator merged = new Accumulator();
        merged.topic = left.topic;
        merged.partition = left.partition;
        merged.maximumOffset = Math.max(left.maximumOffset, right.maximumOffset);
        merged.measurements = delegate.merge(left.measurements, right.measurements);
        return merged;
    }
}
