package com.crypto.api.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 模型推理与漂移监控配置
 */
@Data
@Component
@ConfigurationProperties(prefix = "crypto.model")
public class ModelProperties {

    /**
     * 是否启用模型推理与漂移监控
     */
    private boolean enabled = true;

    /**
     * 推理任务间隔（毫秒）
     */
    private long inferenceIntervalMs = 60000;

    /**
     * 特征快照任务开关
     */
    private boolean featureSnapshotEnabled = true;

    /**
     * 特征快照任务间隔（毫秒）
     */
    private long featureSnapshotIntervalMs = 60000;

    /**
     * 特征计算回看 K 线数量
     */
    private int featureLookbackBars = 120;

    /**
     * 漂移监控任务间隔（毫秒）
     */
    private long driftIntervalMs = 3600000;

    /**
     * 信号后验评估任务间隔（毫秒）
     */
    private long outcomeEvalIntervalMs = 300000;

    /**
     * Canary流量比例（0~1）
     */
    private double canaryRatio = 0.1;

    /**
     * 基线模型名称
     */
    private String baselineModelName = "stat-v1";

    /**
     * Canary模型名称
     */
    private String canaryModelName = "dl-v1";

    /**
     * 监控币对
     */
    private List<String> symbols = List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT");

    private SignalThreshold signal = new SignalThreshold();
    private DriftThreshold drift = new DriftThreshold();
    private OutcomeThreshold outcome = new OutcomeThreshold();

    @Data
    public static class SignalThreshold {
        private double buyThreshold = 0.65;
        private double sellThreshold = 0.35;
    }

    @Data
    public static class DriftThreshold {
        private int windowMinutes = 60;
        private double warnThreshold = 1.5;
        private double alertThreshold = 2.5;
    }

    @Data
    public static class OutcomeThreshold {
        private boolean enabled = true;
        private List<Integer> horizonMinutes = List.of(5, 15, 60);
        private int lookbackHours = 24;
        private int batchLimit = 240;
        private double neutralThresholdBps = 8.0;
    }
}
