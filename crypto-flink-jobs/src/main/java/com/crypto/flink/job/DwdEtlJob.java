package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeEvent;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.schema.TradeEventDeserializationSchema;
import com.crypto.flink.sink.DwdTradeClickHouseSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.util.Collector;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Objects;

/**
 * DWD 明细数仓层 ETL 作业
 *
 * 数据流向: Kafka(crypto-trades) → 数据质量过滤 → 去重(tradeId) → ClickHouse(dwd_trade_norm)
 *
 * 与 TradeIngestJob 的区别:
 *   - TradeIngestJob: 原封不动落盘 ODS（含 raw_json），不做任何过滤
 *   - DwdEtlJob: 剥离 raw_json、过滤低质量数据（dqScore < 0.5）、
 *                按 tradeId 去重（防止 Kafka 重投/多交易所同ID）
 *
 * 独立 consumer group 保证 ODS 和 DWD 两条链路互不影响。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class DwdEtlJob {

    /** 数据质量评分最低阈值 — 低于此值的交易事件视为脏数据 */
    private static final BigDecimal DQ_SCORE_THRESHOLD = new BigDecimal("0.5000");

    public static void main(String[] args) throws Exception {
        // ========== 参数 ==========
        final var params = org.apache.flink.util.ParameterTool.fromArgs(args);
        String kafkaServers = params.get("kafka.bootstrap.servers",
                System.getProperty("kafka.bootstrap.servers", "kafka:29092"));
        String clickhouseUrl = params.get("clickhouse.url",
                System.getProperty("clickhouse.url", "jdbc:clickhouse://clickhouse:8123/crypto_data"));
        String clickhousePassword = params.get("clickhouse.password",
                System.getProperty("clickhouse.password", ""));
        String kafkaGroupId = params.get("kafka.group.id",
                System.getProperty("kafka.group.id", "flink-dwd-etl"));
        String kafkaStartingOffsets = params.get("kafka.starting.offsets",
                System.getProperty("kafka.starting.offsets", "latest"));

        // ========== 环境 ==========
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 1));
        FlinkCheckpointUtils.configure(env, params);

        // ========== Kafka Source ==========
        KafkaSource<TradeEvent> source = KafkaSource.<TradeEvent>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(KafkaTopics.CRYPTO_TRADES)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(resolveOffsetsInitializer(kafkaStartingOffsets))
                .setValueOnlyDeserializer(new TradeEventDeserializationSchema())
                .build();

        DataStream<TradeEvent> rawStream = env.fromSource(
                source,
                WatermarkStrategy.<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                        .withTimestampAssigner((event, ts) ->
                                event.getEventTime() == null ? 0L : event.getEventTime())
                        .withIdleness(Duration.ofMinutes(1)),
                "Kafka Trade Source (DWD)");

        // ========== ETL Pipeline ==========
        DataStream<TradeEvent> dwdStream = rawStream
                // Step 1: 空值 + 有效性校验
                .filter(Objects::nonNull)
                .filter(TradeEvent::isValid)
                // Step 2: 数据质量过滤 — dqScore >= 0.5
                .filter(event -> {
                    BigDecimal score = event.getDqScore();
                    return score != null && score.compareTo(DQ_SCORE_THRESHOLD) >= 0;
                })
                .name("DQ Score Filter (≥0.5)")
                // Step 3: 按 symbol + tradeId 去重（KeyedProcessFunction + ValueState TTL）
                .keyBy(event -> event.getSymbol() + "|" +
                        (event.getTradeId() == null
                                ? "syn-" + event.getEventTime() + "-" + event.getPrice().hashCode()
                                : event.getTradeId()))
                .process(new TradeDeduplicator())
                .name("Trade Deduplicator");

        // ========== Sink to DWD ==========
        dwdStream
                .sinkTo(new DwdTradeClickHouseSink(clickhouseUrl, clickhousePassword))
                .name("DWD ClickHouse Sink (dwd_trade_norm)");

        env.execute("DWD ETL Job — ODS→DWD Trade Normalization");
    }

    /**
     * 基于 Flink Keyed State 的精确去重
     *
     * 以 symbol|tradeId 为 key，首条写入后标记 seen=true，
     * TTL 设为 10 分钟（超过此时间窗口的重复交易视为新数据可重新接纳）。
     */
    private static class TradeDeduplicator extends KeyedProcessFunction<String, TradeEvent, TradeEvent> {
        private transient ValueState<Boolean> seenState;

        @Override
        public void open(OpenContext openContext) throws Exception {
            ValueStateDescriptor<Boolean> desc =
                    new ValueStateDescriptor<>("trade-seen", Types.BOOLEAN);
            // 10分钟 TTL — 超时自动清理，防止状态无限增长
            var ttlConfig = org.apache.flink.api.common.state.StateTtlConfig.newBuilder(
                            java.time.Duration.ofMinutes(10))
                    .setUpdateType(org.apache.flink.api.common.state.StateTtlConfig.UpdateType.OnCreateAndWrite)
                    .setStateVisibility(org.apache.flink.api.common.state.StateTtlConfig.StateVisibility.NeverReturnExpired)
                    .build();
            desc.enableTimeToLive(ttlConfig);
            seenState = getRuntimeContext().getState(desc);
        }

        @Override
        public void processElement(TradeEvent event, Context ctx, Collector<TradeEvent> out) throws Exception {
            Boolean seen = seenState.value();
            if (seen == null || !seen) {
                seenState.update(true);
                out.collect(event);
            }
            // else: 重复数据，丢弃
        }
    }

    private static OffsetsInitializer resolveOffsetsInitializer(String mode) {
        if ("earliest".equalsIgnoreCase(mode)) {
            return OffsetsInitializer.earliest();
        }
        return OffsetsInitializer.latest();
    }
}
