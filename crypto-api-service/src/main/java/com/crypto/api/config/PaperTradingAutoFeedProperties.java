package com.crypto.api.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 模拟盘后端自动喂数配置。
 *
 * <p>后台按账户周期顺序推进已收盘输入；恢复及缺口单独记录，
 * 不将离线补算当作在线决策样本。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "crypto.paper-trading.auto-feed")
public class PaperTradingAutoFeedProperties {

    /** 是否启用自动喂数（默认启用；关闭后仅前端手动喂数） */
    private boolean enabled = true;

    /** 两轮调度的间隔（毫秒），各账户仍按自己的周期判断输入是否已收盘 */
    private long intervalMs = 60_000L;

    /** 单轮账户数上限，候选按独立尝试时间轮转 */
    private int maxAccountsPerCycle = 20;
}
