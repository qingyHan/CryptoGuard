package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.constants.SystemConstants;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.config.KafkaSinkUtils;
import com.crypto.flink.function.VolumeStatisticsAggregateFunction;
import com.crypto.flink.schema.TradeEventDeserializationSchema;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.state.ValueState;
import org.apache.flink.api.common.state.ValueStateDescriptor;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.api.java.tuple.Tuple4;
import org.apache.flink.connector.kafka.sink.KafkaRecordSerializationSchema;
import org.apache.flink.connector.kafka.sink.KafkaSink;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.KeyedProcessFunction;
import org.apache.flink.streaming.api.windowing.assigners.SlidingEventTimeWindows;
import org.apache.flink.util.Collector;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 交易量分析作业
 * <p>
 * 实时监控大额交易（巨鲸）和交易量突增。
 * </p>
 * 
 * <h3>功能模块：</h3>
 * <ol>
 *   <li><strong>巨鲸检测</strong>: 单笔交易金额超过阈值（如 100万 USD）。</li>
 *   <li><strong>异常放量</strong>: 1小时窗口内的总交易量异常。</li>
 * </ol>
 * 
 * <h3>注意：</h3>
 * <p>
 * 当前实现的异常检测逻辑为简化版（Demo Mode）：比较的是“当前窗口总金额”与“窗口内单笔平均金额”。
 * </p>
 * <p>
 * 生产环境可改进:
 * 应引入 Flink Broadcast State，将历史基准线（如昨日此时的均量）广播到所有节点，
 * 从而实现真正的“环比/同比”异常检测。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class VolumeAnalysisJob {

    public static void main(String[] args) throws Exception {
        // 解析命令行参数
        final org.apache.flink.util.ParameterTool params = org.apache.flink.util.ParameterTool.fromArgs(args);
        String kafkaServers = params.get("kafka.bootstrap.servers", "kafka:29092");
        String kafkaGroupId = params.get("kafka.group.id",
                System.getProperty("kafka.group.id", "flink-volume-analysis"));
        String kafkaStartingOffsets = params.get("kafka.starting.offsets",
                System.getProperty("kafka.starting.offsets", "latest"));
        boolean debugPrintEnabled = params.getBoolean("debug.print.enabled",
                Boolean.parseBoolean(System.getProperty("debug.print.enabled", "false")));

        // 创建执行环境
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(env, params);

        // 创建Kafka Source读取交易数据
        KafkaSource<TradeEvent> source = KafkaSource.<TradeEvent>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(KafkaTopics.CRYPTO_TRADES)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setValueOnlyDeserializer(new TradeEventDeserializationSchema())
                .build();

        // 读取交易数据流
        DataStream<TradeEvent> tradeStream = env
                .fromSource(source, WatermarkStrategy
                        .<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                        .withTimestampAssigner((trade, timestamp) ->
                                trade.getEventTime() != null ? trade.getEventTime() : 0L)
                        .withIdleness(Duration.ofMinutes(1)),
                        "Kafka Trade Source");

        // 1. 巨鲸交易检测（单笔交易金额超过阈值）
        DataStream<AlertRecord> whaleTradeAlerts = detectWhaleTrades(tradeStream);

        // 2. 交易量异常检测（1小时窗口内交易量异常）
        DataStream<AlertRecord> volumeAnomalyAlerts = detectVolumeAnomalies(tradeStream);

        // 合并两种预警流
        DataStream<AlertRecord> allAlerts = whaleTradeAlerts.union(volumeAnomalyAlerts);

        // 打印预警
        if (debugPrintEnabled) {
            allAlerts.print("VOLUME_ALERT");
        }

        // Sink到Kafka
        KafkaSink<AlertRecord> kafkaSink = KafkaSinkUtils.withExactlyOnce(
                        KafkaSink.<AlertRecord>builder()
                                .setBootstrapServers(kafkaServers),
                        "volume-alert-sink")
                .setRecordSerializer(KafkaRecordSerializationSchema.builder()
                        .setTopic(KafkaTopics.CRYPTO_ALERTS)
                        .setValueSerializationSchema(new org.apache.flink.api.common.serialization.SerializationSchema<AlertRecord>() {
                            @Override
                            public byte[] serialize(AlertRecord element) {
                                return JsonUtil.toJson(element).getBytes(StandardCharsets.UTF_8);
                            }
                        })
                        .build())
                .build();

        allAlerts.sinkTo(kafkaSink);

        // 执行作业
        env.execute("Volume Analysis Job");
    }

    /**
     * 巨鲸交易检测
     * 检测单笔交易金额超过阈值的大额交易
     *
     * @param tradeStream 交易数据流
     * @return 巨鲸交易预警流
     */
    private static DataStream<AlertRecord> detectWhaleTrades(DataStream<TradeEvent> tradeStream) {
        return tradeStream
                .filter(Objects::nonNull)
                .filter(TradeEvent::isValid)
                .filter(trade -> {
                    BigDecimal amount = trade.calculateAmount();
                    return amount.compareTo(SystemConstants.AlertThresholds.WHALE_TRADE_THRESHOLD) > 0;
                })
                .map(trade -> {
                    BigDecimal amount = trade.calculateAmount();

                    // 判断严重程度（根据交易金额）
                    AlertSeverity severity = AlertSeverity.fromWhaleTradeAmount(amount.doubleValue());

                    // 构建预警消息
                    String message = String.format("检测到%s巨鲸交易: %.2f万美元",
                            trade.getSymbol(),
                            amount.divide(new BigDecimal("10000"), 2, RoundingMode.HALF_UP).doubleValue());

                    // 元数据
                    Map<String, Object> metadata = new HashMap<>();
                    metadata.put("tradeId", trade.getTradeId());
                    metadata.put("tradeAmount", amount);
                    metadata.put("tradeAmountUsd", amount.doubleValue());
                    metadata.put("price", trade.getPrice());
                    metadata.put("quantity", trade.getQuantity());
                    metadata.put("isBuyerMaker", trade.getIsBuyerMaker());
                    metadata.put("tradeTime", DateTimeUtil.timestampToUtcString(trade.getTradeTime()));

                    // 创建预警记录
                    return AlertRecord.builder()
                            .alertId(AlertRecord.generateAlertId())
                            .alertType(AlertType.WHALE_TRADE)
                            .symbol(trade.getSymbol())
                            .severity(severity)
                            .triggerTime(DateTimeUtil.timestampToUtcDateTime(trade.getEventTime()))
                            .currentPrice(trade.getPrice())
                            .changePercent(null)
                            .message(message)
                            .metadata(metadata)
                            .isRead(false)
                            .createdAt(DateTimeUtil.nowUtc())
                            .build();
                });
    }

    /**
     * 交易量异常检测（已修复 A4 算法错误）
     *
     * <p><strong>修复前问题：</strong>该方法原先将「当前窗口总金额 / 单笔均金额」之比作为倒数，
     * 实际上计算出来的是「笔数（tradeCount）」，与是否真实放量无关。
     *
     * <p><strong>修复方案：</strong>
     * <ol>
     *   <li>滑动窗口（1h / 10min）计算当前窗口内<em>单笔均金额</em>（currentAvg = totalVolume / tradeCount）。</li>
     *   <li>使用 Flink {@link ValueState} 保存<em>历史内N个窗口</em>的均金额加权平均（滚动平均）作为基准线。</li>
     *   <li>如果当前平均超过历史平均的 3 倍，则触发预警。这样最少需要<br>
     *       2 个窗口才开始有效（第 1 个窗口仅初始化基准）。</li>
     * </ol>
     *
     * @param tradeStream 交易数据流
     * @return 交易量异常预警流
     */
    private static DataStream<AlertRecord> detectVolumeAnomalies(DataStream<TradeEvent> tradeStream) {

        // Step 1: 滑动窗口计算当前窗口内每笔均金额和总金额
        // Tuple4: (symbol, currentWindowTotal, currentAvgPerTrade, tradeCount)
        DataStream<Tuple4<String, BigDecimal, BigDecimal, Long>> windowStats = tradeStream
                .filter(Objects::nonNull)
                .filter(TradeEvent::isValid)
                .keyBy(TradeEvent::getSymbol)
                .window(SlidingEventTimeWindows.of(Duration.ofHours(1), Duration.ofMinutes(10)))
                .aggregate(new VolumeStatisticsAggregateFunction());

        // Step 2: 使用 KeyedProcessFunction + ValueState 保存历史均金额，与当前窗口对比
        return windowStats
                .keyBy(t -> t.f0)
                .process(new HistoricalVolumeAnomalyDetector())
                .returns(TypeInformation.of(AlertRecord.class));
    }

    /**
     * 基于历史平均的交易量异常检测器
     *
     * <p>状态说明：
     * <ul>
     *   <li>{@code historicalAvgState} 存储历史 N 个窗口的夹权平均，每次新窗口加入时更新。</li>
     *   <li>第一个窗口显示时仅初始化基准，不触发预警，避免冷启动零基准误报。</li>
     *   <li>Checkpoint 恢复后状态自动恢复，检测逻辑不中断。</li>
     * </ul>
     */
    private static class HistoricalVolumeAnomalyDetector
            extends KeyedProcessFunction<String, Tuple4<String, BigDecimal, BigDecimal, Long>, AlertRecord> {

        /** 历史均准单笔金额加权平均 (EWA 近似: histAvg = 0.8*histAvg + 0.2*currentAvg) */
        private transient ValueState<Double> historicalAvgState;
        /** 记录是否已经显示过至少一个窗口的历史均值（冷启动保护） */
        private transient ValueState<Boolean> warmUpState;

        @Override
        public void open(OpenContext ctx) {
            historicalAvgState = getRuntimeContext().getState(
                    new ValueStateDescriptor<>("hist-avg", Types.DOUBLE));
            warmUpState = getRuntimeContext().getState(
                    new ValueStateDescriptor<>("warm-up", Types.BOOLEAN));
        }

        @Override
        public void processElement(
                Tuple4<String, BigDecimal, BigDecimal, Long> tuple,
                Context ctx,
                Collector<AlertRecord> out) throws Exception {

            String symbol       = tuple.f0;
            BigDecimal windowTotal  = tuple.f1;   // 当前窗口总金额
            BigDecimal currentAvg   = tuple.f2;   // 当前窗口单笔均金额 = total/count
            Long       tradeCount   = tuple.f3;

            if (currentAvg == null || currentAvg.compareTo(BigDecimal.ZERO) == 0 || tradeCount == 0) {
                return;
            }

            Double  histAvg = historicalAvgState.value();
            Boolean warmUp  = warmUpState.value();

            if (histAvg == null || warmUp == null || !warmUp) {
                // 冷启动阶段：仅初始化历史均值，不触发预警
                historicalAvgState.update(currentAvg.doubleValue());
                warmUpState.update(true);
                log.debug("[VolAnomaly] {}: 初始化历史均值 = {}", symbol, currentAvg);
                return;
            }

            VolumeAnomalyEvaluation evaluation = evaluateAgainstHistoricalAverage(histAvg, currentAvg);
            if (evaluation.baselineHistoricalAvg() <= 0) {
                historicalAvgState.update(evaluation.updatedHistoricalAvg());
                return;
            }

            if (evaluation.shouldAlert()) {
                AlertSeverity severity = AlertSeverity.fromVolumeMultiplier(evaluation.rawRatio());
                String message = String.format(
                        "%s 交易量异常: 当前1小时单笔均金额为历史均值的 %.1f 倍 (笔数: %d)",
                        symbol, evaluation.rawRatio(), tradeCount);

                Map<String, Object> metadata = new HashMap<>();
                metadata.put("currentWindowTotal", windowTotal);
                metadata.put("currentAvgPerTrade", currentAvg);
                metadata.put("historicalAvg",      evaluation.baselineHistoricalAvg());
                metadata.put("updatedHistoricalAvg", evaluation.updatedHistoricalAvg());
                metadata.put("ratio",              evaluation.rawRatio());
                metadata.put("tradeCount",         tradeCount);
                metadata.put("timeWindow",         "1h/10min-slide");

                out.collect(AlertRecord.builder()
                        .alertId(AlertRecord.generateAlertId())
                        .alertType(AlertType.VOLUME_ANOMALY)
                        .symbol(symbol)
                        .severity(severity)
                        .triggerTime(DateTimeUtil.nowUtc())
                        .currentPrice(null)
                        // changePercent 此处存储当前小时均金额相对历史均值的倍数
                        .changePercent(evaluation.ratioRounded())
                        .message(message)
                        .metadata(metadata)
                        .isRead(false)
                        .createdAt(DateTimeUtil.nowUtc())
                        .build());
            }

            historicalAvgState.update(evaluation.updatedHistoricalAvg());
        }
    }

    static VolumeAnomalyEvaluation evaluateAgainstHistoricalAverage(double historicalAvg, BigDecimal currentAvg) {
        if (currentAvg == null || currentAvg.compareTo(BigDecimal.ZERO) <= 0) {
            return new VolumeAnomalyEvaluation(historicalAvg, historicalAvg, 0.0, BigDecimal.ZERO, false);
        }
        if (historicalAvg <= 0) {
            return new VolumeAnomalyEvaluation(historicalAvg, currentAvg.doubleValue(), 0.0, BigDecimal.ZERO, false);
        }

        double rawRatio = currentAvg.doubleValue() / historicalAvg;
        BigDecimal ratioRounded = BigDecimal.valueOf(rawRatio).setScale(2, RoundingMode.HALF_UP);
        boolean shouldAlert = BigDecimal.valueOf(rawRatio)
                .compareTo(SystemConstants.AlertThresholds.VOLUME_MULTIPLIER_THRESHOLD) > 0;
        double updatedHistoricalAvg = 0.8 * historicalAvg + 0.2 * currentAvg.doubleValue();

        return new VolumeAnomalyEvaluation(
                historicalAvg,
                updatedHistoricalAvg,
                rawRatio,
                ratioRounded,
                shouldAlert
        );
    }

    static record VolumeAnomalyEvaluation(
            double baselineHistoricalAvg,
            double updatedHistoricalAvg,
            double rawRatio,
            BigDecimal ratioRounded,
            boolean shouldAlert) {
    }

}

