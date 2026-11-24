package com.crypto.api.service;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.common.entity.KlineData;
import com.crypto.common.exception.DataValidationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FR-42：策略预览在最近的 1m K 线上回放，与监控引擎用同一组判定函数（{@link StrategyTriggers}）与同样的 5 分钟冷却。
 */
@DisplayName("策略预览（FR-42）")
class StrategyPreviewServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 5, 12, 0);

    private final ClickHouseRepository clickHouse = mock(ClickHouseRepository.class);
    private final StrategyPreviewService service = new StrategyPreviewService(clickHouse, () -> NOW);

    /** {@code count} 根 1m K 线，最后一根在 NOW 之前收盘；第 i 根由 {@code bar} 给出收盘价、成交量与成交额。 */
    private void serve(int count, IntFunction<BigDecimal[]> bar) {
        List<KlineData> newestFirst = new ArrayList<>();
        for (int i = count - 1; i >= 0; i--) {
            BigDecimal[] values = bar.apply(i);
            LocalDateTime open = NOW.minusMinutes(count - i);
            newestFirst.add(KlineData.builder().symbol("BTC-USDT").interval("1m").openTime(open)
                    .closeTime(open.plusMinutes(1)).open(values[0]).high(values[0]).low(values[0]).close(values[0])
                    .volume(values[1]).quoteVolume(values[2]).build());
        }
        when(clickHouse.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), any(), any(), anyInt())).thenReturn(newestFirst);
    }

    private static BigDecimal[] bar(String close, String volume, String quote) {
        return new BigDecimal[] {new BigDecimal(close), new BigDecimal(volume), new BigDecimal(quote)};
    }

    @Test
    @DisplayName("价格暴涨按 timeWindow 分钟前的收盘价判定，命中后冷却 5 分钟")
    void priceSpikeCountsHitsWithTheEnginesCooldown() {
        // 1 小时窗口 + 5 分钟回看；第 30 根起价格从 100 跳到 110 并保持 → 30..34 分钟内比 5 分钟前高 10%
        serve(65, i -> i < 30 ? bar("100", "1", "100") : bar("110", "1", "110"));

        StrategyPreviewService.Preview preview = service.preview("PRICE_SPIKE", "btc-usdt",
                Map.of("threshold", 5, "timeWindow", 5), 1);

        assertThat(preview.symbol()).isEqualTo("BTC-USDT");
        assertThat(preview.bars()).isEqualTo(60);
        // 30..34 五根都满足；冷却 5 分钟内只算第一根
        assertThat(preview.hits()).isEqualTo(1);
        assertThat(preview.hitTimes()).containsExactly(NOW.minusMinutes(65 - 30).plusMinutes(1));
        assertThat(preview.complete()).isTrue();
    }

    @Test
    @DisplayName("价格暴跌按负向变化判定；暴涨不算")
    void priceDropIsTheNegativeChange() {
        serve(65, i -> i < 30 ? bar("100", "1", "100") : bar("110", "1", "110"));
        assertThat(service.preview("PRICE_DROP", "BTC-USDT", Map.of("threshold", 5, "timeWindow", 5), 1).hits())
                .isZero();

        serve(65, i -> i < 30 ? bar("100", "1", "100") : bar("90", "1", "90"));
        assertThat(service.preview("PRICE_DROP", "BTC-USDT", Map.of("threshold", 5, "timeWindow", 5), 1).hits())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("成交量异常为最近一根对基准窗口均值的倍数，巨鲸为单根成交额")
    void volumeAndWhaleUseTheSameMeasuresAsTheEngine() {
        // 1 小时基准 + 1 小时预览；第 100 根成交量为其余的 5 倍、成交额 50 万
        serve(121, i -> i == 100 ? bar("100", "5", "500000") : bar("100", "1", "100000"));

        assertThat(service.preview("VOLUME_ANOMALY", "BTC-USDT", Map.of("multiplier", 3, "baseWindow", 1), 1).hits())
                .isEqualTo(1);
        assertThat(service.preview("VOLUME_ANOMALY", "BTC-USDT", Map.of("multiplier", 6, "baseWindow", 1), 1).hits())
                .isZero();
        assertThat(service.preview("WHALE_TRADE", "BTC-USDT", Map.of("minAmount", 400_000), 1).hits()).isEqualTo(1);
        // 每根都不低于 10 万：每 5 分钟冷却后再算一次 → 60 分钟 12 次
        assertThat(service.preview("WHALE_TRADE", "BTC-USDT", Map.of("minAmount", 100_000), 1).hits()).isEqualTo(12);
    }

    @Test
    @DisplayName("回看数据不足时如实标记，不算作没有命中的完整结果")
    void missingLookbackIsSaidNotHidden() {
        serve(30, i -> bar("100", "1", "100"));

        StrategyPreviewService.Preview preview = service.preview("PRICE_SPIKE", "BTC-USDT",
                Map.of("threshold", 5, "timeWindow", 60), 1);

        assertThat(preview.complete()).isFalse();
        assertThat(preview.bars()).isEqualTo(30);
    }

    @Test
    @DisplayName("参数按策略规则校验，越界或不执行的类型拒绝；窗口 1–24 小时")
    void invalidRequestsAreRefusedBeforeReading() {
        assertThatThrownBy(() -> service.preview("PRICE_SPIKE", "BTC-USDT", Map.of("threshold", 500, "timeWindow", 5), 1))
                .isInstanceOf(DataValidationException.class).hasMessageContaining("parameters.threshold");
        assertThatThrownBy(() -> service.preview("VOLATILITY_ALERT", "BTC-USDT", Map.of(), 1))
                .isInstanceOf(DataValidationException.class).hasMessageContaining("strategyType");
        assertThatThrownBy(() -> service.preview("WHALE_TRADE", "BTC-USDT", Map.of("minAmount", 100_000), 25))
                .isInstanceOf(DataValidationException.class).hasMessageContaining("hours");
        assertThatThrownBy(() -> service.preview("WHALE_TRADE", " ", Map.of("minAmount", 100_000), 1))
                .isInstanceOf(DataValidationException.class).hasMessageContaining("symbol");
        verify(clickHouse, never()).queryCanonicalKlineData(any(), any(), any(), any(), anyInt());
    }
}
