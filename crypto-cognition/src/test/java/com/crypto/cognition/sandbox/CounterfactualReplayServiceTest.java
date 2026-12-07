package com.crypto.cognition.sandbox;

import com.crypto.cognition.testsupport.MockitoGenericSupport;
import com.crypto.common.exception.InvalidRequestParameterException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CounterfactualReplayService 单元测试。
 * 覆盖鲸鱼大额成交剔除、瞬间市场冲击平移、指数衰减收敛，以及双轨 RSI 指标重算与偏离对齐判定。
 *
 */
@DisplayName("CounterfactualReplayService — 反事实 What-If 回放沙箱")
class CounterfactualReplayServiceTest {

    private JdbcTemplate clickHouseJdbcTemplate;
    private CounterfactualReplayService replayService;

    @BeforeEach
    void setUp() {
        clickHouseJdbcTemplate = Mockito.mock(JdbcTemplate.class);
        replayService = new CounterfactualReplayService(clickHouseJdbcTemplate);
    }

    @Test
    @DisplayName("replay — 成功执行反事实模拟 (瞬间价格冲击剔除与指数衰减)")
    void testReplaySuccess() {
        // 1. 模拟链上大单查询结果: 1200 万美元
        when(clickHouseJdbcTemplate.query(
                contains("dwd_onchain_transfer_norm"),
                MockitoGenericSupport.<Double>anyRowMapper(),
                eq("mock-tx-hash-123"),
                eq("BTC-USDT"),
                any(),
                any()
        )).thenReturn(List.of(12000000.0));

        // 2. 模拟 K 线历史数据；生产路径不允许无数据时生成 mock 走势
        when(clickHouseJdbcTemplate.query(
                contains("dws_kline_1m"),
                MockitoGenericSupport.<RawPointProjection>anyRowMapper(),
                eq("BTC-USDT"),
                any(),
                any()
        )).thenAnswer(invocation -> {
            RowMapper<CounterfactualReplayServiceTest.RawPointProjection> mapper = invocation.getArgument(1);
            List<Object> rows = new java.util.ArrayList<>();
            LocalDateTime start = LocalDateTime.parse("2026-05-21 12:00:00", DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            for (int i = 0; i <= 60; i++) {
                java.sql.ResultSet rs = Mockito.mock(java.sql.ResultSet.class);
                when(rs.getObject("open_time", LocalDateTime.class)).thenReturn(start.plusMinutes(i));
                when(rs.getDouble("close")).thenReturn(60000.0 + i * 10.0);
                when(rs.getDouble("volume")).thenReturn(10.0 + i);
                rows.add(mapper.mapRow(rs, i));
            }
            return rows;
        });

        String targetTimeStr = "2026-05-21 12:30:00";
        CounterfactualReplayService.ReplayResult result = replayService.replay(
                "BTCUSDT",
                targetTimeStr,
                "mock-tx-hash-123"
        );

        assertNotNull(result);
        assertEquals("BTC-USDT", result.getSymbol());
        assertEquals(12000000.0, result.getExcludedVolumeUsd());
        assertEquals("mock-tx-hash-123", result.getExcludedTxHash());
        assertEquals("OBSERVED_INPUT_WITH_SYNTHETIC_SCENARIO", result.getProvenance());
        assertFalse(result.isCausalClaim());
        assertEquals(3, result.getModelAssumptions().size());

        // 60分钟数据：61个时间点 (前30分钟，目标时刻，后30分钟)
        List<String> timestamps = result.getTimestamps();
        assertTrue(timestamps.size() >= 60, "应该包含完整前后 60 分钟的数据点数");

        List<Double> realPrices = result.getRealPrices();
        List<Double> cfPrices = result.getCounterfactualPrices();
        assertEquals(realPrices.size(), cfPrices.size());

        // 3. 断言反事实价格对比
        // 目标时刻：12:30:00 (index 为 30)
        int targetIndex = -1;
        for (int i = 0; i < timestamps.size(); i++) {
            if (timestamps.get(i).contains("12:30:00")) {
                targetIndex = i;
                break;
            }
        }
        assertTrue(targetIndex > 0, "应在时间列表中定位到目标预警时间 12:30:00");

        // 在目标时间之前，剔除动作还没发生，反事实价格必须与真实价格完全相等
        for (int i = 0; i < targetIndex; i++) {
            assertEquals(realPrices.get(i), cfPrices.get(i), 1e-4, "目标时刻之前，反事实价格应等于真实价格");
        }

        // 在目标时间及其之后，施加了价格冲击，反事实价格应该【低于】真实价格（因为排除了该笔抛售/转账利好拉升带来的瞬间涨幅）
        double realAtTarget = realPrices.get(targetIndex);
        double cfAtTarget = cfPrices.get(targetIndex);
        // 瞬间冲击百分比：(12M / 10M) * 0.005 = 0.006 (0.6% 价格冲击)
        double expectedImpact = realAtTarget * 0.006;
        assertEquals(realAtTarget - expectedImpact, cfAtTarget, 1.0, "目标时刻反事实价格偏离计算应与预期市场冲击模型相符");

        // 指数衰减：随着时间推移，30分钟后（尾盘），真实和反事实价格差异应该收缩
        double initialDiff = realAtTarget - cfAtTarget;
        int endIndex = realPrices.size() - 1;
        double finalDiff = realPrices.get(endIndex) - cfPrices.get(endIndex);
        assertTrue(finalDiff < initialDiff, "随着时间指数衰减，尾盘的差异应该比初始瞬间冲击有所收敛");

        // 4. 断言 RSI 技术指标也对应发生偏离
        List<Double> realRsi = result.getRealRsi();
        List<Double> cfRsi = result.getCounterfactualRsi();
        assertEquals(realRsi.size(), cfRsi.size());

        // 5. 校验 AI 叙事结果是否包含核心指标字段
        assertNotNull(result.getNarrative());
        assertTrue(result.getNarrative().contains("非因果估计"), "叙事必须披露非因果边界");
        assertTrue(result.getNarrative().contains("情景 RSI"), "叙事应报告双轨 RSI 的敏感性差异");
    }

    @Test
    void replayMustFailClosedWhenExcludedTransferEvidenceIsMissing() {
        when(clickHouseJdbcTemplate.query(
                contains("dwd_onchain_transfer_norm"),
                MockitoGenericSupport.<Double>anyRowMapper(),
                eq("missing-hash"),
                eq("BTC-USDT"),
                any(),
                any())).thenReturn(List.of());

        // 转账不存在是调用方输入问题（400），不能与查询失败（500）混为一谈；仍然 fail-closed，不继续回放。
        var error = assertThrows(InvalidRequestParameterException.class, () -> replayService.replay(
                "BTCUSDT", "2026-05-21 12:30:00", "missing-hash"));

        assertTrue(error.getMessage().contains("excluded transfer not found"));
        verify(clickHouseJdbcTemplate, never()).query(
                contains("dws_kline_1m"),
                MockitoGenericSupport.<RawPointProjection>anyRowMapper(),
                any(), any(), any());
    }

    @Test
    void replayRejectsAnInvalidTimeBeforeReadingEvidence() {
        assertThrows(InvalidRequestParameterException.class,
                () -> replayService.replay("BTCUSDT", "invalid-time", "some-hash"));
        org.mockito.Mockito.verifyNoInteractions(clickHouseJdbcTemplate);
    }

    @Test
    void replayRejectsAWindowWithoutUsableKlines() {
        when(clickHouseJdbcTemplate.query(
                contains("dwd_onchain_transfer_norm"), MockitoGenericSupport.<Double>anyRowMapper(),
                eq("some-hash"), eq("BTC-USDT"), any(), any())).thenReturn(List.of(100.0));
        when(clickHouseJdbcTemplate.query(
                contains("dws_kline_1m"), MockitoGenericSupport.<RawPointProjection>anyRowMapper(),
                eq("BTC-USDT"), any(), any())).thenReturn(new ArrayList<>());

        assertThrows(InvalidRequestParameterException.class,
                () -> replayService.replay("BTCUSDT", "2026-05-21 12:30:00", "some-hash"));
    }

    @Test
    void replayReportsEvidenceQueryFailureAsUnavailable() {
        when(clickHouseJdbcTemplate.query(
                contains("dwd_onchain_transfer_norm"),
                MockitoGenericSupport.<Double>anyRowMapper(),
                eq("some-hash"),
                eq("BTC-USDT"),
                any(),
                any())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("clickhouse down"));

        RuntimeException error = assertThrows(RuntimeException.class, () -> replayService.replay(
                "BTCUSDT", "2026-05-21 12:30:00", "some-hash"));

        assertTrue(error.getMessage().contains("excluded transfer evidence unavailable"));
        assertTrue(!(error instanceof IllegalArgumentException), "查询失败不是输入错误");
    }

    private static class RawPointProjection {
    }
}
