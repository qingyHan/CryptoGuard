package com.crypto.api.config;

import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/**
 * 同步回测的数据量预算。
 *
 * <p>回测在请求线程内一次性载入数据并在内存中逐条执行，TICK 模式每笔成交生成一根 bar 与一个权益点。
 * 超过预算时直接拒绝（{@code BACKTEST_DATA_TOO_LARGE}），不做静默截断：截断会让回测只覆盖区间前段，
 * 结果看似完整实则错误。默认值按 API 堆 640 MiB 与 {@code backtest_runs.result_json}（MEDIUMTEXT）容量估算。</p>
 */
@Data
@Validated
@Component
@ConfigurationProperties(prefix = "crypto.backtest")
public class BacktestLimitsProperties {

    /** TICK 引擎允许的最大成交笔数（每笔成交即一个 bar 与一个权益点） */
    @Min(1)
    private int tickMaxRows = 100_000;

    /** 成交聚合为 bar 时允许载入的最大成交笔数 */
    @Min(1)
    private int tradeMaxRows = 300_000;

    /** K 线数据源允许载入的最大 bar 数（31 天 1m 约 44,640 根） */
    @Min(1)
    private int klineMaxRows = 100_000;
}
