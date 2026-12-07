package com.crypto.flink.function;

import com.crypto.common.entity.TradeEvent;
import org.apache.flink.api.common.eventtime.TimestampAssigner;
import org.apache.flink.api.common.eventtime.TimestampAssignerSupplier;
import org.apache.flink.api.common.eventtime.WatermarkGenerator;
import org.apache.flink.api.common.eventtime.WatermarkGeneratorSupplier;
import org.apache.flink.api.common.eventtime.WatermarkOutput;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;

import java.time.Clock;
import java.time.Duration;

/** 在 Kafka 分区内，只用合格成交推进 K 线水位。成交本身仍使用原始事件时间。 */
public final class KlineTradeWatermarks implements WatermarkStrategy<TradeEvent> {

    private static final long serialVersionUID = 1L;

    private final WatermarkStrategy<TradeEvent> delegate;
    private final Clock clock;

    public KlineTradeWatermarks(Duration disorder, Duration idleness) {
        this(disorder, idleness, Clock.systemUTC());
    }

    KlineTradeWatermarks(Duration disorder, Duration idleness, Clock clock) {
        this.delegate = WatermarkStrategy.<TradeEvent>forBoundedOutOfOrderness(disorder).withIdleness(idleness);
        this.clock = clock;
    }

    @Override
    public TimestampAssigner<TradeEvent> createTimestampAssigner(TimestampAssignerSupplier.Context context) {
        return (trade, timestamp) -> trade == null || trade.getEventTime() == null
                ? Long.MIN_VALUE : trade.getEventTime();
    }

    @Override
    public WatermarkGenerator<TradeEvent> createWatermarkGenerator(WatermarkGeneratorSupplier.Context context) {
        WatermarkGenerator<TradeEvent> generator = delegate.createWatermarkGenerator(context);
        return new WatermarkGenerator<>() {
            @Override
            public void onEvent(TradeEvent trade, long timestamp, WatermarkOutput output) {
                if (trade != null && trade.isValid()) {
                    // 只限制水位输入，保留成交的事件时刻和对应窗口。
                    generator.onEvent(trade, Math.min(timestamp, clock.millis()), output);
                }
            }

            @Override
            public void onPeriodicEmit(WatermarkOutput output) {
                generator.onPeriodicEmit(output);
            }
        };
    }
}
