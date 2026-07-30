package com.crypto.api.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * [P5-A4] 模拟盘后端自动喂数配置。
 *
 * <p>无人值守期间由后端定时把最新完整
 * 1m K 线喂给实时模式账户，保证 outcome 样本持续积累。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "crypto.paper-trading.auto-feed")
public class PaperTradingAutoFeedProperties {

    /** 是否启用自动喂数（默认启用；关闭后仅前端手动喂数） */
    private boolean enabled = true;

    /** 调度间隔（毫秒），与 1m K 线节奏对齐 */
    private long intervalMs = 60_000L;

    /** 单轮最多处理的账户数（速率限制，P4-4 遗留硬要求） */
    private int maxAccountsPerCycle = 20;
}
