package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.TradeEvent;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.schema.TradeEventDeserializationSchema;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.AggregateFunction;
import org.apache.flink.api.common.functions.OpenContext;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.streaming.api.datastream.AsyncDataStream;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.async.ResultFuture;
import org.apache.flink.streaming.api.functions.async.RichAsyncFunction;
import org.apache.flink.streaming.api.functions.windowing.ProcessWindowFunction;
import org.apache.flink.streaming.api.windowing.assigners.SlidingEventTimeWindows;
import org.apache.flink.streaming.api.windowing.windows.TimeWindow;
import org.apache.flink.util.Collector;
import org.apache.flink.util.ParameterTool;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.io.Serializable;
import java.time.Duration;
import java.util.Collections;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 信任评分滚动计算作业 (3.2)
 * <p>
 * 从 Kafka {@code crypto-trades-dwd} 主题实时消费清洗后的交易事件，
 * 按 (symbol, sourceExchange) 分组，使用 <b>1 分钟滑动窗口、10 秒滑动步长</b>
 * 计算每个交易对在每个数据源上的滚动平均 dqScore（信任评分）。
 * 计算结果通过 Flink Async I/O 异步写入 Redis，
 * key 格式为 {@code cognition:trust:{source}:{symbol}}，TTL 为 2 小时。
 * </p>
 *
 * <h3>容错策略：</h3>
 * <ul>
 *   <li>Redis 不可用时记录 WARN 日志并跳过写入，不阻塞主数据管道</li>
 *   <li>dqScore 为 null 时兜底为 1.0（完全信任）</li>
 * </ul>
 *
 * @author Antigravity
 * @since 2.1.0
 */
@Slf4j
public class TrustScoreRollingJob {

    /** Redis key TTL：2 小时 */
    private static final int REDIS_TTL_SECONDS = 7200;

    public static void main(String[] args) throws Exception {
        // 解析命令行参数
        final ParameterTool params = ParameterTool.fromArgs(args);

        String kafkaServers = params.get("kafka.bootstrap.servers", "kafka:29092");
        String kafkaGroupId = params.get("kafka.group.id", "flink-trust-score-job");
        String kafkaStartingOffsets = params.get("kafka.starting.offsets", "latest");
        String redisHost = params.get("redis.host", "redis");
        int redisPort = params.getInt("redis.port", 6379);

        log.info("TrustScoreRollingJob 正在启动: kafkaServers={}, redisHost={}:{}", kafkaServers, redisHost, redisPort);

        // 创建流处理执行环境
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.getConfig().setGlobalJobParameters(params);
        env.setParallelism(params.getInt("parallelism", 2));
        FlinkCheckpointUtils.configure(env, params);

        // ── 1. 创建 Kafka DWD 交易事件数据源 ──
        KafkaSource<TradeEvent> source = KafkaSource.<TradeEvent>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(KafkaTopics.CRYPTO_TRADES_DWD)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setValueOnlyDeserializer(new TradeEventDeserializationSchema())
                .build();

        DataStream<TradeEvent> rawStream = env.fromSource(source, WatermarkStrategy
                .<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                .withTimestampAssigner((event, timestamp) ->
                        event.getEventTime() != null ? event.getEventTime() : System.currentTimeMillis())
                .withIdleness(Duration.ofSeconds(30)), "Kafka DWD Trade Source");

        // ── 2. 1 分钟滑动窗口（10 秒步长）滚动聚合信任评分 ──
        DataStream<TrustScoreResult> aggregatedStream = rawStream
                .filter(Objects::nonNull)
                .keyBy(event -> safe(event.getSymbol()) + ":" + safe(event.getSourceExchange()))
                .window(SlidingEventTimeWindows.of(Duration.ofMinutes(1), Duration.ofSeconds(10)))
                .aggregate(new TrustAggregator(), new TrustProcessWindowFunction())
                .name("1min Sliding Trust Score Aggregation");

        // ── 3. 异步写入 Redis (Async I/O) ──
        DataStream<TrustScoreResult> resultStream = AsyncDataStream.unorderedWait(
                aggregatedStream,
                new RedisTrustWriterAsyncFunction(redisHost, redisPort),
                10, TimeUnit.SECONDS,
                100
        ).name("Async Redis Trust Writer");

        if (params.getBoolean("debug.print.enabled", false)) {
            resultStream.print("TrustScore");
        }

        env.execute("Trust Score Rolling Job");
    }

    private static String safe(String val) {
        return val == null ? "" : val;
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 内部类
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * 信任评分窗口累加器。
     * <p>
     * 在 Flink 滑动窗口内持续累计 dqScore 总和与事件计数，用于最终计算滚动平均。
     * </p>
     */
    public static class TrustAccumulator implements Serializable {
        private static final long serialVersionUID = 1L;

        String symbol;
        String source;
        double sumDqScore;
        int count;
    }

    /**
     * 信任评分聚合结果。
     * <p>
     * 承载单个窗口的聚合输出：交易对、数据源、平均 dqScore 以及窗口结束时间戳。
     * </p>
     */
    public static class TrustScoreResult implements Serializable {
        private static final long serialVersionUID = 1L;

        private String symbol;
        private String source;
        private double avgDqScore;
        private long windowEnd;

        /**
         * 默认构造函数
         */
        public TrustScoreResult() {
        }

        /**
         * 全参构造函数
         *
         * @param symbol     交易对
         * @param source     数据源
         * @param avgDqScore 平均 dqScore
         * @param windowEnd  窗口结束时间戳
         */
        public TrustScoreResult(String symbol, String source, double avgDqScore, long windowEnd) {
            this.symbol = symbol;
            this.source = source;
            this.avgDqScore = avgDqScore;
            this.windowEnd = windowEnd;
        }

        public String getSymbol() {
            return symbol;
        }

        public void setSymbol(String symbol) {
            this.symbol = symbol;
        }

        public String getSource() {
            return source;
        }

        public void setSource(String source) {
            this.source = source;
        }

        public double getAvgDqScore() {
            return avgDqScore;
        }

        public void setAvgDqScore(double avgDqScore) {
            this.avgDqScore = avgDqScore;
        }

        public long getWindowEnd() {
            return windowEnd;
        }

        public void setWindowEnd(long windowEnd) {
            this.windowEnd = windowEnd;
        }

        @Override
        public String toString() {
            return "TrustScoreResult{" +
                    "symbol='" + symbol + '\'' +
                    ", source='" + source + '\'' +
                    ", avgDqScore=" + avgDqScore +
                    ", windowEnd=" + windowEnd +
                    '}';
        }
    }

    /**
     * 信任评分滑动窗口聚合函数。
     * <p>
     * 将每条 {@link TradeEvent} 的 dqScore 累加到 {@link TrustAccumulator}，
     * 最终输出窗口内的平均信任评分。dqScore 为 null 时兜底为 1.0（完全信任）。
     * 当累加器为空（count=0）时同样返回 1.0 作为默认信任值。
     * </p>
     */
    public static class TrustAggregator implements AggregateFunction<TradeEvent, TrustAccumulator, TrustScoreResult> {
        private static final long serialVersionUID = 1L;

        /** dqScore 为 null 时的默认信任分 */
        private static final double DEFAULT_TRUST_SCORE = 1.0;

        @Override
        public TrustAccumulator createAccumulator() {
            return new TrustAccumulator();
        }

        @Override
        public TrustAccumulator add(TradeEvent value, TrustAccumulator accum) {
            if (accum.symbol == null) {
                accum.symbol = value.getSymbol();
                accum.source = value.getSourceExchange();
            }
            double score = value.getDqScore() != null ? value.getDqScore().doubleValue() : DEFAULT_TRUST_SCORE;
            accum.sumDqScore += score;
            accum.count++;
            return accum;
        }

        @Override
        public TrustScoreResult getResult(TrustAccumulator accum) {
            double avg = accum.count > 0 ? accum.sumDqScore / accum.count : DEFAULT_TRUST_SCORE;
            TrustScoreResult result = new TrustScoreResult();
            result.setSymbol(accum.symbol);
            result.setSource(accum.source);
            result.setAvgDqScore(avg);
            return result;
        }

        @Override
        public TrustAccumulator merge(TrustAccumulator a, TrustAccumulator b) {
            if (a.symbol == null) return b;
            if (b.symbol == null) return a;
            a.sumDqScore += b.sumDqScore;
            a.count += b.count;
            return a;
        }
    }

    /**
     * 将窗口结束时间戳绑定至聚合结果的 ProcessWindowFunction。
     */
    public static class TrustProcessWindowFunction
            extends ProcessWindowFunction<TrustScoreResult, TrustScoreResult, String, TimeWindow> {
        private static final long serialVersionUID = 1L;

        @Override
        public void process(String key, Context context,
                            Iterable<TrustScoreResult> elements,
                            Collector<TrustScoreResult> out) {
            TrustScoreResult result = elements.iterator().next();
            result.setWindowEnd(context.window().getEnd());
            out.collect(result);
        }
    }

    /**
     * 通过 Async I/O 将信任评分异步写入 Redis 的 RichAsyncFunction。
     * <p>
     * Redis key 格式：{@code cognition:trust:{source}:{symbol}}，
     * 值为平均 dqScore 的字符串表示，TTL 为 2 小时。
     * Redis 不可用时仅记录 WARN 日志，不阻塞数据管道。
     * </p>
     */
    public static class RedisTrustWriterAsyncFunction extends RichAsyncFunction<TrustScoreResult, TrustScoreResult> {
        private static final long serialVersionUID = 1L;

        private static final int POOL_MAX_TOTAL = 20;
        private static final int POOL_MAX_IDLE = 10;
        private static final int POOL_MIN_IDLE = 5;
        private static final long POOL_MAX_WAIT_MS = 3000L;
        private static final int JEDIS_CONNECT_TIMEOUT_MS = 5000;

        private final String redisHost;
        private final int redisPort;
        private transient JedisPool jedisPool;

        /**
         * 构造函数
         *
         * @param redisHost Redis 主机地址
         * @param redisPort Redis 端口
         */
        public RedisTrustWriterAsyncFunction(String redisHost, int redisPort) {
            this.redisHost = redisHost;
            this.redisPort = redisPort;
        }

        @Override
        public void open(OpenContext context) throws Exception {
            super.open(context);
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(POOL_MAX_TOTAL);
            poolConfig.setMaxIdle(POOL_MAX_IDLE);
            poolConfig.setMinIdle(POOL_MIN_IDLE);
            poolConfig.setTestOnBorrow(true);
            poolConfig.setTestWhileIdle(true);
            poolConfig.setMaxWait(Duration.ofMillis(POOL_MAX_WAIT_MS));
            this.jedisPool = new JedisPool(poolConfig, redisHost, redisPort, JEDIS_CONNECT_TIMEOUT_MS);
            log.info("RedisTrustWriter 连接池已创建: {}:{}", redisHost, redisPort);
        }

        @Override
        public void asyncInvoke(TrustScoreResult input, ResultFuture<TrustScoreResult> resultFuture) {
            if (input == null) {
                resultFuture.complete(Collections.emptyList());
                return;
            }

            CompletableFuture.runAsync(() -> {
                String redisKey = "cognition:trust:" + safe(input.getSource()) + ":" + safe(input.getSymbol());
                String value = String.valueOf(input.getAvgDqScore());
                try (Jedis jedis = jedisPool.getResource()) {
                    jedis.setex(redisKey, REDIS_TTL_SECONDS, value);
                    log.debug("信任评分已写入 Redis: key={}, value={}", redisKey, value);
                } catch (Exception e) {
                    log.warn("写入 Redis 信任评分失败 (key={}): {}，已跳过写入", redisKey, e.getMessage());
                }
            }).whenComplete((ignored, throwable) -> {
                if (throwable != null) {
                    log.warn("异步写入 Redis 信任评分异常: {}", throwable.getMessage());
                }
                // 无论 Redis 写入成功与否，均放行数据，不阻塞管道
                resultFuture.complete(Collections.singletonList(input));
            });
        }

        @Override
        public void close() throws Exception {
            if (jedisPool != null && !jedisPool.isClosed()) {
                jedisPool.close();
                log.info("RedisTrustWriter 连接池已关闭");
            }
            super.close();
        }

        private static String safe(String val) {
            return val == null ? "" : val;
        }
    }
}
