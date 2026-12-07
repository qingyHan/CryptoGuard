package com.crypto.flink.function;

import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.metrics.Counter;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;
import org.apache.flink.util.OutputTag;
import org.apache.flink.util.function.SerializableFunction;

import java.time.Duration;
import java.time.Clock;
import java.util.Objects;

/** 无 checkpoint 启动时，首次观察的窗口可能缺失前缀。 */
public final class CompleteWindowBootstrapGuard<T> extends KeyedProcessFunction<String, T, T> {

    private static final long serialVersionUID = 1L;
    private final long durationMillis;
    private final SerializableFunction<T, Long> timestamp;
    private final OutputTag<T> excludedOutput;
    private final Clock clock;
    private transient long startupWindow;
    private transient ValueState<Long> bootstrapWindow;
    private transient Counter excluded;

    public CompleteWindowBootstrapGuard(Duration duration, SerializableFunction<T, Long> timestamp,
            OutputTag<T> excludedOutput) {
        this(duration, timestamp, excludedOutput, Clock.systemUTC());
    }

    CompleteWindowBootstrapGuard(Duration duration, SerializableFunction<T, Long> timestamp,
            OutputTag<T> excludedOutput, Clock clock) {
        this.durationMillis = Objects.requireNonNull(duration).toMillis();
        if (durationMillis <= 0) throw new IllegalArgumentException("Bootstrap window duration must be positive");
        this.timestamp = Objects.requireNonNull(timestamp);
        this.excludedOutput = Objects.requireNonNull(excludedOutput);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public void open(OpenContext context) throws Exception {
        bootstrapWindow = getRuntimeContext().getState(new ValueStateDescriptor<>("canonical-bootstrap-window", Types.LONG));
        excluded = getRuntimeContext().getMetricGroup().counter("canonical_bootstrap_excluded_total");
        startupWindow = Math.floorDiv(clock.millis(), durationMillis);
    }

    @Override
    public void processElement(T event, Context context, Collector<T> output) throws Exception {
        Objects.requireNonNull(event, "Bootstrap guard input is required");
        long window = Math.floorDiv(timestamp.apply(event), durationMillis);
        Long firstWindow = bootstrapWindow.value();
        if (firstWindow == null) {
            // 首条消息可能是旧事件，不能让它把启动时仍不完整的当前窗口误判为完整。
            firstWindow = Math.max(window, startupWindow);
            bootstrapWindow.update(firstWindow);
        }
        if (window <= firstWindow) {
            excluded.inc();
            context.output(excludedOutput, event);
            return;
        }
        output.collect(event);
    }

}
