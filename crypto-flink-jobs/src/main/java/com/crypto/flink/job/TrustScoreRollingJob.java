package com.crypto.flink.job;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.TradeEvent;
import com.crypto.flink.config.FlinkCheckpointUtils;
import com.crypto.flink.schema.DecodedKafkaRecord;
import com.crypto.flink.schema.JsonKafkaRecordDeserializationSchema;
import com.crypto.flink.schema.KafkaDecodedSource;
import com.crypto.flink.sink.RedisPoolFactory;

import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.AggregateFunction;
import org.apache.flink.api.common.functions.OpenContext;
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
import org.apache.kafka.clients.consumer.ConsumerConfig;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.io.Serializable;
import java.time.Duration;
import java.util.Collections;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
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
 *   <li>dqScore 缺失或窗口内存在未评分事件时不发布信任值（fail-closed），避免恢复满信任</li>
 * </ul>
 *
 */
@Slf4j
public class TrustScoreRollingJob {

    /** Redis key TTL：2 小时 */
    private static final int REDIS_TTL_SECONDS = 7200;
    static final int REDIS_MAX_IN_FLIGHT = 100;
    private static final String WRITE_IF_NEWER_SCRIPT = """
            local current = redis.call('GET', KEYS[2])
            local incoming = tonumber(ARGV[2])
            if current and tonumber(current) and incoming and tonumber(current) > incoming then
              return 0
            end
            redis.call('SETEX', KEYS[1], ARGV[3], ARGV[1])
            redis.call('SETEX', KEYS[2], ARGV[3], ARGV[2])
            return 1
            """;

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
        KafkaSource<DecodedKafkaRecord<TradeEvent>> source = KafkaSource.<DecodedKafkaRecord<TradeEvent>>builder()
                .setBootstrapServers(kafkaServers)
                .setTopics(KafkaTopics.CRYPTO_TRADES_DWD)
                .setGroupId(kafkaGroupId)
                .setStartingOffsets(FlinkCheckpointUtils.resolveOffsetsInitializer(kafkaStartingOffsets))
                .setProperty(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed")
                .setDeserializer(new JsonKafkaRecordDeserializationSchema<>(TradeEvent.class, TradeEvent.SCHEMA_ID))
                .build();

        DataStream<TradeEvent> rawStream = KafkaDecodedSource.read(env, source, WatermarkStrategy
                .<TradeEvent>forBoundedOutOfOrderness(Duration.ofSeconds(5))
                .withTimestampAssigner((event, timestamp) ->
                        event == null || event.getEventTime() == null ? 0L : event.getEventTime())
                .withIdleness(Duration.ofSeconds(30)), "Kafka DWD Trade Source",
                kafkaServers, "trust-score-rolling-job-malformed", TradeEvent.class);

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
                REDIS_MAX_IN_FLIGHT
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
        int scoredCount;
        int missingDqCount;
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
        private boolean available;
        private int sampleCount;
        private int missingDqCount;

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
            this.available = true;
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

        public boolean isAvailable() {
            return available;
        }

        public void setAvailable(boolean available) {
            this.available = available;
        }

        public int getSampleCount() {
            return sampleCount;
        }

        public void setSampleCount(int sampleCount) {
            this.sampleCount = sampleCount;
        }

        public int getMissingDqCount() {
            return missingDqCount;
        }

        public void setMissingDqCount(int missingDqCount) {
            this.missingDqCount = missingDqCount;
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
     * 将每条 {@link TradeEvent} 的 dqScore 累加到 {@link TrustAccumulator}。
     * 缺失 dqScore 的事件只计入缺失计数，不参与平均值；只要窗口含缺失值，结果就标记为不可用，
     * Redis 写入端会跳过发布。空累加器同样不可用。
     * </p>
     */
    public static class TrustAggregator implements AggregateFunction<TradeEvent, TrustAccumulator, TrustScoreResult> {
        private static final long serialVersionUID = 1L;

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
            accum.count++;
            if (value.getDqScore() == null
                    || value.getDqScore().doubleValue() < 0.0d
                    || value.getDqScore().doubleValue() > 1.0d
                    || !Double.isFinite(value.getDqScore().doubleValue())) {
                accum.missingDqCount++;
                return accum;
            }
            accum.sumDqScore += value.getDqScore().doubleValue();
            accum.scoredCount++;
            return accum;
        }

        @Override
        public TrustScoreResult getResult(TrustAccumulator accum) {
            boolean available = accum.count > 0
                    && accum.scoredCount == accum.count
                    && accum.missingDqCount == 0;
            double avg = available ? accum.sumDqScore / accum.scoredCount : 0.0d;
            TrustScoreResult result = new TrustScoreResult();
            result.setSymbol(accum.symbol);
            result.setSource(accum.source);
            result.setAvgDqScore(avg);
            result.setAvailable(available);
            result.setSampleCount(accum.count);
            result.setMissingDqCount(accum.missingDqCount);
            return result;
        }

        @Override
        public TrustAccumulator merge(TrustAccumulator a, TrustAccumulator b) {
            if (a.symbol == null) return b;
            if (b.symbol == null) return a;
            a.sumDqScore += b.sumDqScore;
            a.count += b.count;
            a.scoredCount += b.scoredCount;
            a.missingDqCount += b.missingDqCount;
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
        private static final int IO_THREADS = 4;

        private final String redisHost;
        private final int redisPort;
        private transient JedisPool jedisPool;
        private transient ExecutorService ioExecutor;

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
            this.jedisPool = RedisPoolFactory.create(
                    poolConfig, redisHost, redisPort, JEDIS_CONNECT_TIMEOUT_MS);
            ThreadFactory threadFactory = runnable -> {
                Thread thread = new Thread(runnable, "trust-score-redis-io");
                thread.setDaemon(true);
                return thread;
            };
            this.ioExecutor = new ThreadPoolExecutor(
                    IO_THREADS,
                    IO_THREADS,
                    0L,
                    TimeUnit.MILLISECONDS,
                    // 完成回调释放 Flink 名额时，worker 可能尚未退出；队列必须独立
                    // 容纳全部 in-flight 请求，不能减去仍被回调占用的线程数。
                    new ArrayBlockingQueue<>(REDIS_MAX_IN_FLIGHT),
                    threadFactory,
                    new ThreadPoolExecutor.AbortPolicy());
            log.info("RedisTrustWriter 连接池已创建: {}:{}", redisHost, redisPort);
        }

        @Override
        public void asyncInvoke(TrustScoreResult input, ResultFuture<TrustScoreResult> resultFuture) {
            if (input == null) {
                resultFuture.complete(Collections.emptyList());
                return;
            }
            if (!input.isAvailable()) {
                log.warn("窗口包含未评分交易，跳过信任评分发布: symbol={}, source={}, samples={}, missingDq={}",
                        input.getSymbol(), input.getSource(), input.getSampleCount(), input.getMissingDqCount());
                resultFuture.complete(Collections.singletonList(input));
                return;
            }
            ExecutorService executor = ioExecutor;
            if (executor == null) {
                resultFuture.complete(Collections.singletonList(input));
                return;
            }

            try {
                CompletableFuture.runAsync(() -> {
                    String redisKey = RedisKeys.buildTrustScoreKey(input.getSource(), input.getSymbol());
                    String timeKey = RedisKeys.buildTrustScoreEventTimeKey(input.getSource(), input.getSymbol());
                    String value = String.valueOf(input.getAvgDqScore());
                    try (Jedis jedis = jedisPool.getResource()) {
                        jedis.eval(WRITE_IF_NEWER_SCRIPT,
                                java.util.List.of(redisKey, timeKey),
                                java.util.List.of(value, String.valueOf(input.getWindowEnd()),
                                        String.valueOf(REDIS_TTL_SECONDS)));
                        log.debug("信任评分已写入 Redis: key={}, value={}", redisKey, value);
                    } catch (Exception e) {
                        log.warn("写入 Redis 信任评分失败 (key={}): {}，已跳过写入", redisKey, e.getMessage());
                    }
                }, executor).whenComplete((ignored, throwable) -> {
                    if (throwable != null) {
                        log.warn("异步写入 Redis 信任评分异常: {}", throwable.getMessage());
                    }
                    // 无论 Redis 写入成功与否，均放行数据，不阻塞管道
                    resultFuture.complete(Collections.singletonList(input));
                });
            } catch (RejectedExecutionException rejected) {
                // Redis 写入是旁路能力，队列耗尽时丢弃旁路写入但必须释放 Flink in-flight 槽位。
                log.warn("Redis 信任评分写入队列已满，跳过旁路写入: symbol={}, source={}",
                        input.getSymbol(), input.getSource());
                resultFuture.complete(Collections.singletonList(input));
            }
        }

        @Override
        public void close() throws Exception {
            if (ioExecutor != null) {
                ioExecutor.shutdownNow();
                try {
                    if (!ioExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                        log.warn("RedisTrustWriter 线程池未在关闭超时内结束");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                ioExecutor = null;
            }
            if (jedisPool != null && !jedisPool.isClosed()) {
                jedisPool.close();
                log.info("RedisTrustWriter 连接池已关闭");
            }
            super.close();
        }
    }
}
