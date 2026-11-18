package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.Trade;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 撮合口径封装透明性契约。
 *
 * <p>调研结论（2026-07-26）：{@link PaperTradingEngine} 是 {@link BacktestTradingEngine}
 * 的薄封装，撮合口径由构造统一——不存在"第二套撮合实现"。本测试守卫的是**封装层**：
 * 重复/陈旧 bar 保护与信号归一化不得让同一 bar+信号序列产生与直喂内核不同的
 * 成交、资金与费用结果。若本测试变红，说明封装层开始引入自己的撮合语义——
 * 那是"回测验证过的策略上模拟盘"这条动线失去可比性的开端。</p>
 */
@DisplayName("PaperTradingEngine — 对 BacktestTradingEngine 的封装透明性")
class PaperTradingEngineParityTest {

    private record BarFixture(long ts, String open, String close, String signal) {
    }

    /** 含 BUY→HOLD→SELL→BUY→SELL 的完整回合，滑点与手续费非零 */
    private static final List<BarFixture> SEQUENCE = List.of(
            new BarFixture(60_000L, "100.00", "101.00", "BUY"),
            new BarFixture(120_000L, "101.50", "102.30", "HOLD"),
            new BarFixture(180_000L, "102.10", "99.80", "SELL"),
            new BarFixture(240_000L, "99.50", "98.70", "BUY"),
            new BarFixture(300_000L, "98.90", "103.40", "SELL"),
            new BarFixture(360_000L, "103.10", "104.00", "HOLD"));

    @Test
    @DisplayName("同一 bar+信号序列：经 PaperTradingEngine 与直喂内核的成交/资金/费用逐项一致")
    void wrapperMustNotDistortMatching() {
        BacktestParams params = params();

        BacktestTradingEngine direct = new BacktestTradingEngine("parity-direct", params);
        for (BarFixture bar : SEQUENCE) {
            direct.onBar(bar.ts(), new BigDecimal(bar.open()), new BigDecimal(bar.close()),
                    bar.signal(), bar.signal());
        }

        PaperTradingEngine wrapped = PaperTradingEngine.start("parity-acc", "BTC-USDT", "MANUAL", params);
        PaperTradingSnapshot snapshot = null;
        for (BarFixture bar : SEQUENCE) {
            snapshot = wrapped.onBar(request(bar));
        }

        assertThat(snapshot).isNotNull();
        assertParity(finalizedResult(direct), java.util.Objects.requireNonNull(snapshot).getResult());
        assertThat(wrapped.snapshotState().getCash())
                .as("现金状态必须一致")
                .isEqualByComparingTo(direct.snapshotState().getCash());
    }

    @Test
    @DisplayName("封装层的重复 bar 保护只允许拦截、不允许改写：重复喂同一 bar 后结果仍与单次直喂一致")
    void duplicateBarGuardMustOnlySuppressNotMutate() {
        BacktestParams params = params();

        BacktestTradingEngine direct = new BacktestTradingEngine("parity-dup", params);
        for (BarFixture bar : SEQUENCE) {
            direct.onBar(bar.ts(), new BigDecimal(bar.open()), new BigDecimal(bar.close()),
                    bar.signal(), bar.signal());
        }

        PaperTradingEngine wrapped = PaperTradingEngine.start("parity-dup-acc", "BTC-USDT", "MANUAL", params);
        PaperTradingSnapshot snapshot = null;
        for (BarFixture bar : SEQUENCE) {
            snapshot = wrapped.onBar(request(bar));
            // 每根 bar 都重复喂一次：时间戳未推进，必须被静默拦截且不改变任何状态
            snapshot = wrapped.onBar(request(bar));
        }

        assertThat(snapshot).isNotNull();
        assertParity(finalizedResult(direct), java.util.Objects.requireNonNull(snapshot).getResult());
    }

    @Test
    @DisplayName("封装层信号归一化与内核大小写敏感路径一致：小写信号不得产生分叉")
    void signalNormalizationMustMatchKernelBehaviour() {
        BacktestParams params = params();

        // 内核对信号的解释以 normalize 后为准——封装层把 "buy" 归一为 "BUY"，
        // 直喂内核时也用归一后的值，两侧必须同结果。
        BacktestTradingEngine direct = new BacktestTradingEngine("parity-norm", params);
        direct.onBar(60_000L, new BigDecimal("100"), new BigDecimal("101"), "BUY", "BUY");
        direct.onBar(120_000L, new BigDecimal("101"), new BigDecimal("104"), "SELL", "SELL");

        PaperTradingEngine wrapped = PaperTradingEngine.start("parity-norm-acc", "BTC-USDT", "MANUAL", params);
        wrapped.onBar(request(new BarFixture(60_000L, "100", "101", "buy")));
        PaperTradingSnapshot snapshot = wrapped.onBar(request(new BarFixture(120_000L, "101", "104", "sell")));

        assertThat(snapshot).isNotNull();
        assertParity(finalizedResult(direct), java.util.Objects.requireNonNull(snapshot).getResult());
    }

    /** 直喂路径补齐与封装层 snapshot() 相同的指标计算步骤，保证比较口径一致 */
    private BacktestResult finalizedResult(BacktestTradingEngine engine) {
        BacktestResult result = engine.getResult();
        BacktestMetricsCalculator.apply(result, engine.getInitialCash(), engine.getMarkedEquity(),
                engine.getTotalFees(), engine.getTotalSlippage());
        return result;
    }

    private void assertParity(BacktestResult direct, BacktestResult wrapped) {
        assertThat(wrapped.getTrades()).as("成交笔数").hasSameSizeAs(direct.getTrades());
        for (int i = 0; i < direct.getTrades().size(); i++) {
            Trade d = direct.getTrades().get(i);
            Trade w = wrapped.getTrades().get(i);
            assertThat(w.getTimestamp()).as("成交#%d 时间戳", i).isEqualTo(d.getTimestamp());
            assertThat(w.getType()).as("成交#%d 方向", i).isEqualTo(d.getType());
            assertThat(w.getPrice()).as("成交#%d 价格（含滑点）", i).isEqualByComparingTo(d.getPrice());
            assertThat(w.getQuantity()).as("成交#%d 数量", i).isEqualByComparingTo(d.getQuantity());
        }
        assertThat(wrapped.getEquityCurve()).as("净值曲线点数").hasSameSizeAs(direct.getEquityCurve());
        assertThat(wrapped.getFinalCapital()).as("期末资金").isEqualTo(direct.getFinalCapital());
        assertThat(wrapped.getTotalReturn()).as("总收益率").isEqualTo(direct.getTotalReturn());
    }

    private BacktestParams params() {
        return BacktestParams.builder()
                .symbol("BTC-USDT")
                .strategyType("MANUAL")
                .interval("1m")
                .startTime(0L)
                .endTime(400_000L)
                .initialCash(new BigDecimal("10000"))
                .feeRate(new BigDecimal("0.001"))
                .slippageBps(5)
                .positionSize(new BigDecimal("0.5"))
                .build();
    }

    private PaperTradingBarRequest request(BarFixture bar) {
        return PaperTradingBarRequest.builder()
                .timestamp(bar.ts())
                .open(new BigDecimal(bar.open()))
                .close(new BigDecimal(bar.close()))
                .signal(bar.signal())
                .signalLabel(bar.signal())
                .feedMode("MANUAL_DEBUG")
                .interval("1m")
                .build();
    }
}
