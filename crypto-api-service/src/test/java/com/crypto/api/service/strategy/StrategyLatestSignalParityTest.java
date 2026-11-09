package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.Trade;
import com.crypto.api.service.support.PaperTradingEngine;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationContext;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FR-18：模拟盘按账户策略在最新 K 线上计算的信号，必须与回测在同一根 K 线上给出的信号一致。
 *
 * <p>守卫方式：逐根 K 线把「截至该根的历史」交给 {@link TradingStrategy#latestSignal}，
 * 用得到的信号逐根喂模拟盘引擎；最终成交必须与同一序列上的回测逐笔相同。</p>
 */
@DisplayName("策略最新信号与回测逐根一致（FR-18）")
public class StrategyLatestSignalParityTest {

    public static TradingStrategyRegistry registry() {
        // 共享夹具：按需新建原型实例，并非每个用例都会解析策略
        ApplicationContext context = mock(ApplicationContext.class,
                org.mockito.Mockito.withSettings().strictness(org.mockito.quality.Strictness.LENIENT));
        when(context.getBean(any(Class.class))).thenAnswer(invocation -> {
            Class<?> type = invocation.getArgument(0);
            return type.getDeclaredConstructor().newInstance();
        });
        return new TradingStrategyRegistry(List.of(new MacdStrategy(), new RsiStrategy(),
                new BollingerStrategy(), new KdjStrategy()), context);
    }

    /** 带趋势与两段周期的确定性序列，足以让四个策略都产生多次进出场。 */
    public static List<KlineData> series(int count) {
        List<KlineData> klines = new ArrayList<>();
        LocalDateTime start = LocalDateTime.of(2026, 1, 1, 0, 0);
        double previous = 100.0;
        for (int i = 0; i < count; i++) {
            double close = 100.0 + 10.0 * Math.sin(i / 7.0) + 3.0 * Math.sin(i / 2.3) + 0.05 * i;
            klines.add(KlineData.builder()
                    .symbol("BTC-USDT")
                    .interval("1m")
                    .openTime(start.plusMinutes(i))
                    .open(decimal(previous))
                    .high(decimal(Math.max(previous, close) + 1.0))
                    .low(decimal(Math.min(previous, close) - 1.0))
                    .close(decimal(close))
                    .volume(BigDecimal.TEN)
                    .build());
            previous = close;
        }
        return klines;
    }

    private static BigDecimal decimal(double value) {
        return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP);
    }

    public static BacktestParams params(String strategyType) {
        return BacktestParams.builder()
                .symbol("BTC-USDT")
                .strategyType(strategyType)
                .interval("1m")
                .startTime(0L)
                .endTime(1L)
                .initialCash(new BigDecimal("10000"))
                .feeRate(new BigDecimal("0.001"))
                .slippageBps(5)
                .positionSize(new BigDecimal("0.95"))
                .strategyParams(Map.of())
                .build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"MACD", "RSI", "BOLLINGER", "KDJ"})
    @DisplayName("逐根喂入最新信号的模拟盘与整段回测的成交逐笔相同")
    void paperFedWithLatestSignalsTradesExactlyLikeTheBacktest(String strategyType) {
        TradingStrategyRegistry registry = registry();
        List<KlineData> klines = series(300);
        BacktestParams params = params(strategyType);

        BacktestResult backtest = registry.resolve(strategyType).run(klines, params);
        assertThat(backtest.getTrades()).as("序列须让策略真正交易，否则一致性没有意义").hasSizeGreaterThan(2);

        int required = registry.resolve(strategyType).requiredBars(params);
        PaperTradingEngine paper = PaperTradingEngine.start("parity-" + strategyType, "BTC-USDT", strategyType, params);
        for (int i = required - 1; i < klines.size(); i++) {
            AbstractTradingStrategy.SignalResult signal =
                    registry.resolve(strategyType).latestSignal(klines.subList(0, i + 1), params);
            KlineData bar = klines.get(i);
            paper.onBar(PaperTradingBarRequest.builder()
                    .timestamp(DateTimeUtil.utcDateTimeToTimestamp(bar.getOpenTime()))
                    .open(bar.getOpen())
                    .close(bar.getClose())
                    .signal(signal.signal())
                    .signalLabel(signal.label())
                    .build());
        }
        List<Trade> paperTrades = paper.close(klines.get(klines.size() - 1).getClose()).getResult().getTrades();

        assertThat(paperTrades).hasSameSizeAs(backtest.getTrades());
        for (int i = 0; i < paperTrades.size(); i++) {
            Trade expected = backtest.getTrades().get(i);
            Trade actual = paperTrades.get(i);
            assertThat(actual.getType()).as("trade %s type", i).isEqualTo(expected.getType());
            assertThat(actual.getTimestamp()).as("trade %s time", i).isEqualTo(expected.getTimestamp());
            assertThat(actual.getPrice()).as("trade %s price", i).isEqualByComparingTo(expected.getPrice());
            assertThat(actual.getQuantity()).as("trade %s quantity", i).isEqualByComparingTo(expected.getQuantity());
            assertThat(actual.getSignal()).as("trade %s signal", i).isEqualTo(expected.getSignal());
        }
    }

    @Test
    @DisplayName("历史不足预热所需时明确拒绝，不以观望顶替")
    void tooLittleHistoryIsRefused() {
        TradingStrategyRegistry registry = registry();
        BacktestParams params = params("MACD");
        int required = registry.resolve("MACD").requiredBars(params);

        assertThatThrownBy(() -> registry.resolve("MACD").latestSignal(series(required - 1), params))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(registry.resolve("MACD").latestSignal(series(required), params)).isNotNull();
    }

    @Test
    @DisplayName("所需 K 线数随策略参数变化")
    void requiredBarsFollowsStrategyParams() {
        TradingStrategyRegistry registry = registry();
        BacktestParams defaults = params("MACD");
        BacktestParams slower = params("MACD");
        slower.setStrategyParams(Map.of("slowPeriod", 40, "signalPeriod", 9));

        assertThat(registry.resolve("MACD").requiredBars(defaults)).isEqualTo(26 + 9 - 1 + 1);
        assertThat(registry.resolve("MACD").requiredBars(slower)).isEqualTo(40 + 9 - 1 + 1);
    }

    @Test
    @DisplayName("最新一根没有收盘价时拒绝，不拿前一根的信号冒充")
    void latestBarWithoutCloseIsRefused() {
        TradingStrategyRegistry registry = registry();
        List<KlineData> klines = series(100);
        klines.get(klines.size() - 1).setClose(null);

        assertThatThrownBy(() -> registry.resolve("RSI").latestSignal(klines, params("RSI")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
