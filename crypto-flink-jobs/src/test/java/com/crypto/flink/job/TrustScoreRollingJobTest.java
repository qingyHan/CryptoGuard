package com.crypto.flink.job;

import com.crypto.common.entity.TradeEvent;
import com.crypto.flink.job.TrustScoreRollingJob.TrustAccumulator;
import com.crypto.flink.job.TrustScoreRollingJob.TrustAggregator;
import com.crypto.flink.job.TrustScoreRollingJob.TrustScoreResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.flink.api.common.functions.DefaultOpenContext;
import org.apache.flink.streaming.api.functions.async.ResultFuture;
import com.crypto.flink.sink.RedisPoolFactory;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/**
 * {@link TrustScoreRollingJob} 内部聚合逻辑单元测试。
 * <p>
 * 重点覆盖 {@link TrustAggregator} 的累加、合并、边界防御等场景，
 * 确保信任评分滚动计算在各类输入下均能正确工作。
 * </p>
 *
 */
class TrustScoreRollingJobTest {

    private TrustAggregator aggregator;

    @BeforeEach
    void setUp() {
        aggregator = new TrustAggregator();
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisWriterAcceptsFullInFlightCapacityWhileCompletedCallbacksStillOwnWorkers() throws Exception {
        JedisPool pool = mock(JedisPool.class);
        Jedis jedis = mock(Jedis.class);
        when(pool.getResource()).thenReturn(jedis);
        CountDownLatch callbacksEntered = new CountDownLatch(4);
        CountDownLatch releaseWrites = new CountDownLatch(1);
        CountDownLatch releaseCallbacks = new CountDownLatch(1);
        int capacity = TrustScoreRollingJob.REDIS_MAX_IN_FLIGHT;
        CountDownLatch writesCompleted = new CountDownLatch(capacity);
        when(jedis.eval(anyString(), anyList(), anyList())).thenAnswer(invocation -> {
            assertTrue(releaseWrites.await(10, TimeUnit.SECONDS));
            return 1L;
        });
        var writer = new TrustScoreRollingJob.RedisTrustWriterAsyncFunction("unused", 6379);
        try (var factory = mockStatic(RedisPoolFactory.class)) {
            factory.when(() -> RedisPoolFactory.create(any(), anyString(), anyInt(), anyInt()))
                    .thenReturn(pool);
            writer.open(DefaultOpenContext.INSTANCE);
            try {
                ResultFuture<TrustScoreResult> completed = mock(ResultFuture.class);
                doAnswer(invocation -> {
                    // 模拟 Flink 已释放 in-flight 槽位，但完成回调尚未退出工作线程。
                    callbacksEntered.countDown();
                    assertTrue(releaseCallbacks.await(10, TimeUnit.SECONDS));
                    return null;
                }).when(completed).complete(anyCollection());
                for (int i = 0; i < 4; i++) {
                    writer.asyncInvoke(new TrustScoreResult("BTC-USDT", "binance", 0.9, i), completed);
                }
                releaseWrites.countDown();
                assertTrue(callbacksEntered.await(5, TimeUnit.SECONDS));
                ResultFuture<TrustScoreResult> pending = mock(ResultFuture.class);
                doAnswer(invocation -> {
                    writesCompleted.countDown();
                    return null;
                }).when(pending).complete(anyCollection());
                for (int i = 0; i < capacity; i++) {
                    writer.asyncInvoke(new TrustScoreResult("BTC-USDT", "binance", 0.9, i + 4), pending);
                }
                // 线程尚未释放，提前 complete 只能来自错误的队列拒绝分支。
                verifyNoInteractions(pending);
                releaseCallbacks.countDown();
                assertTrue(writesCompleted.await(5, TimeUnit.SECONDS));
                verify(jedis, times(capacity + 4)).eval(anyString(), anyList(), anyList());
            } finally {
                releaseWrites.countDown();
                releaseCallbacks.countDown();
                writer.close();
            }
        }
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 1. 累加器初始状态
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * 验证新创建的累加器处于零值初始状态。
     */
    @Test
    void testCreateAccumulator_初始状态() {
        TrustAccumulator accum = aggregator.createAccumulator();

        assertNotNull(accum, "累加器不应为 null");
        assertEquals(0.0, accum.sumDqScore, 1e-9, "初始 sumDqScore 应为 0");
        assertEquals(0, accum.count, "初始 count 应为 0");
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 2. 单条事件累加
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * 添加一条 dqScore=0.9 的交易事件，验证累加器正确记录分数与计数。
     */
    @Test
    void testAdd_单条交易事件累加() {
        TrustAccumulator accum = aggregator.createAccumulator();
        TradeEvent event = buildTradeEvent("BTC-USDT", "binance", new BigDecimal("0.9"));

        aggregator.add(event, accum);

        assertEquals(0.9, accum.sumDqScore, 1e-9, "sumDqScore 应为 0.9");
        assertEquals(1, accum.count, "count 应为 1");
        assertEquals("BTC-USDT", accum.symbol);
        assertEquals("binance", accum.source);
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 3. 多条不同源的事件聚合
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * 分别向两个独立累加器添加来自 binance 和 okx 的事件，
     * 验证各累加器独立计数与求和。
     */
    @Test
    void testAdd_多条不同源的事件聚合() {
        // binance 累加器
        TrustAccumulator binanceAccum = aggregator.createAccumulator();
        aggregator.add(buildTradeEvent("BTC-USDT", "binance", new BigDecimal("0.95")), binanceAccum);
        aggregator.add(buildTradeEvent("BTC-USDT", "binance", new BigDecimal("0.85")), binanceAccum);

        // okx 累加器
        TrustAccumulator okxAccum = aggregator.createAccumulator();
        aggregator.add(buildTradeEvent("BTC-USDT", "okx", new BigDecimal("0.70")), okxAccum);

        assertEquals(2, binanceAccum.count, "binance 累加器 count 应为 2");
        assertEquals(1.80, binanceAccum.sumDqScore, 1e-9, "binance 累加器 sumDqScore 应为 1.80");
        assertEquals("binance", binanceAccum.source);

        assertEquals(1, okxAccum.count, "okx 累加器 count 应为 1");
        assertEquals(0.70, okxAccum.sumDqScore, 1e-9, "okx 累加器 sumDqScore 应为 0.70");
        assertEquals("okx", okxAccum.source);
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 4. 滚动平均 DQ 分计算
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * 三条 dqScore 分别为 0.8、0.9、1.0 的事件，平均值应为 0.9。
     */
    @Test
    void testGetResult_滚动平均DQ分计算() {
        TrustAccumulator accum = aggregator.createAccumulator();
        aggregator.add(buildTradeEvent("ETH-USDT", "binance", new BigDecimal("0.8")), accum);
        aggregator.add(buildTradeEvent("ETH-USDT", "binance", new BigDecimal("0.9")), accum);
        aggregator.add(buildTradeEvent("ETH-USDT", "binance", new BigDecimal("1.0")), accum);

        TrustScoreResult result = aggregator.getResult(accum);

        assertNotNull(result);
        assertEquals("ETH-USDT", result.getSymbol());
        assertEquals("binance", result.getSource());
        assertEquals(0.9, result.getAvgDqScore(), 1e-9, "平均 dqScore 应为 0.9");
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 5. 空累加器防御
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * 累加器无事件（count=0）时，getResult 应标记为不可用，而不是伪造满信任。
     */
    @Test
    void testGetResult_空累加器防御() {
        TrustAccumulator accum = aggregator.createAccumulator();

        TrustScoreResult result = aggregator.getResult(accum);

        assertNotNull(result);
        assertEquals(0.0, result.getAvgDqScore(), 1e-9, "空累加器不得伪造信任分");
        assertEquals(false, result.isAvailable());
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 6. 双累加器合并
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * 模拟来自不同分区的两个累加器合并，验证 sumDqScore 与 count 正确叠加。
     */
    @Test
    void testMerge_双累加器合并() {
        TrustAccumulator a = aggregator.createAccumulator();
        aggregator.add(buildTradeEvent("SOL-USDT", "binance", new BigDecimal("0.8")), a);
        aggregator.add(buildTradeEvent("SOL-USDT", "binance", new BigDecimal("0.9")), a);

        TrustAccumulator b = aggregator.createAccumulator();
        aggregator.add(buildTradeEvent("SOL-USDT", "binance", new BigDecimal("1.0")), b);

        TrustAccumulator merged = aggregator.merge(a, b);

        assertEquals(3, merged.count, "合并后 count 应为 3");
        assertEquals(2.7, merged.sumDqScore, 1e-9, "合并后 sumDqScore 应为 2.7");
        assertEquals("SOL-USDT", merged.symbol);

        // 验证合并后的平均值
        TrustScoreResult result = aggregator.getResult(merged);
        assertEquals(0.9, result.getAvgDqScore(), 1e-9, "合并后平均 dqScore 应为 0.9");
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 7. 空 DqScore 安全兜底
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * dqScore 为 null 的交易事件不得被兜底为满信任，应标记窗口结果不可用。
     */
    @Test
    void testAdd_空DqScore安全兜底() {
        TrustAccumulator accum = aggregator.createAccumulator();
        TradeEvent event = buildTradeEvent("BTC-USDT", "okx", null);

        aggregator.add(event, accum);

        assertEquals(1, accum.count, "null dqScore 事件仍应计入样本总数");
        assertEquals(0.0, accum.sumDqScore, 1e-9, "null dqScore 不应写入评分总和");
        assertEquals(1, accum.missingDqCount);

        TrustScoreResult result = aggregator.getResult(accum);
        assertEquals(0.0, result.getAvgDqScore(), 1e-9, "缺失 dqScore 时不得输出满信任");
        assertEquals(false, result.isAvailable());
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 8. 零 DqScore 记录
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * dqScore=0 的交易事件应被正确累加，不与 null 混淆。
     */
    @Test
    void testAdd_零DqScore记录() {
        TrustAccumulator accum = aggregator.createAccumulator();
        aggregator.add(buildTradeEvent("DOGE-USDT", "binance", BigDecimal.ZERO), accum);
        aggregator.add(buildTradeEvent("DOGE-USDT", "binance", new BigDecimal("1.0")), accum);

        assertEquals(2, accum.count, "count 应为 2");
        assertEquals(1.0, accum.sumDqScore, 1e-9, "sumDqScore 应为 0.0 + 1.0 = 1.0");

        TrustScoreResult result = aggregator.getResult(accum);
        assertEquals(0.5, result.getAvgDqScore(), 1e-9, "平均值应为 (0 + 1.0) / 2 = 0.5");
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 辅助方法
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * 构建测试用交易事件
     *
     * @param symbol         交易对
     * @param sourceExchange 来源交易所
     * @param dqScore        数据质量评分
     * @return 构建好的 TradeEvent
     */
    private TradeEvent buildTradeEvent(String symbol, String sourceExchange, BigDecimal dqScore) {
        return TradeEvent.builder()
                .symbol(symbol)
                .sourceExchange(sourceExchange)
                .sourceSymbol(symbol)
                .tradeId(1001L)
                .eventTime(1710000000000L)
                .tradeTime(1710000000000L)
                .price(new BigDecimal("65000.12"))
                .quantity(new BigDecimal("0.0500"))
                .isBuyerMaker(Boolean.FALSE)
                .latencyMs(120L)
                .dqScore(dqScore)
                .build();
    }
}
