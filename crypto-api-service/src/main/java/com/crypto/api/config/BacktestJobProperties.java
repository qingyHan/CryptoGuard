package com.crypto.api.config;

import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/**
 * 回测任务的并发与失联判定（FR-13）。
 *
 * <p>两层上限：本实例同时执行 {@code maxConcurrent} 个、排队 {@code queueCapacity} 个（线程池有界，满则 503）；
 * 每个用户进行中（排队或执行）的任务不超过 {@code maxActivePerUser} 个（跨实例按库计数，超出 429）。
 * 执行实例每 {@code heartbeatIntervalMs} 刷新心跳；心跳超过 {@code staleAfterMs} 未更新的进行中任务判为失联并标失败。</p>
 */
@Data
@Validated
@Component
@ConfigurationProperties(prefix = "crypto.backtest.jobs")
public class BacktestJobProperties {

    @Min(1)
    private int maxConcurrent = 2;

    @Min(0)
    private int queueCapacity = 8;

    @Min(1)
    private int maxActivePerUser = 2;

    @Min(1000)
    private long heartbeatIntervalMs = 15_000L;

    /** 至少为心跳间隔的 4 倍，避免一次心跳延迟就误判失联。 */
    @Min(4000)
    private long staleAfterMs = 120_000L;
}
