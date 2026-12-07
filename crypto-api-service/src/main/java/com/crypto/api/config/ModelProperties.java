package com.crypto.api.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.List;

/**
 * 模型推理与漂移监控配置
 */
@Data
@Component
@ConfigurationProperties(prefix = "crypto.model")
@Validated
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
    @Positive
    private int featureLookbackBars = 120;

    /** 实时特征的最大年龄为 K 线周期加处理延迟，单位为毫秒。 */
    @PositiveOrZero
    private long featureProcessingDelayMs = 120_000L;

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
    private double canaryRatio = 0.0;

    /**
     * 基线模型名称
     */
    private String baselineModelName = "rule-baseline";

    /**
     * 基线模型版本，用于信号全链路追踪。
     */
    private String baselineModelVersion = "rule-baseline-2026-08";

    /**
     * 基线模型训练/校准窗口描述。
     */
    private String baselineTrainingWindow = "deterministic-rule-spec-2026-08";

    /**
     * 基线模型产物 URI。
     */
    private String baselineArtifactUri = "rules://deterministic-signal-score";

    /**
     * 基线模型产物校验指纹。
     */
    private String baselineArtifactSha256 = "c6bebea94fb82254ccfc6519877f04d42f3c093f5a638472c23445da24aff4b1";

    /**
     * 基线模型训练数据集描述。
     */
    private String baselineTrainingDataset = "rules://deterministic-signal-score";

    /**
     * Canary模型名称
     */
    private String canaryModelName = "linear-candidate";

    /** Canary 模型版本，用于离线训练权重追踪。 */
    private String canaryModelVersion = "linear-candidate-2026-08";

    /**
     * Canary模型训练窗口描述。
     */
    private String canaryTrainingWindow = "candidate-training-not-scheduled";

    /**
     * Canary模型产物 URI。
     */
    private String canaryArtifactUri = "worker://training/linear-candidate";

    /**
     * Canary模型产物校验指纹。
     */
    private String canaryArtifactSha256 = "0000000000000000000000000000000000000000000000000000000000000000";

    /**
     * Canary模型训练数据集描述。
     */
    private String canaryTrainingDataset = "worker://training/linear-candidate";

    /**
     * 特征集版本。
     */
    private String featureVersion = "technical-1m";

    /**
     * Java 特征快照发布周期，省略或空列表使用全部规范模型周期。
     */
    private List<String> featureTimeframes = ModelTimeframes.supported();

    /**
     * 监控币对
     */
    private List<String> symbols = List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT");

    /**
     * 受控训练与影子验证配置。
     */
    private Training training = new Training();

    private SignalThreshold signal = new SignalThreshold();
    private DriftThreshold drift = new DriftThreshold();
    private OutcomeThreshold outcome = new OutcomeThreshold();
    @Valid
    private Gate gate = new Gate();

    @Data
    public static class Gate {
        private boolean refreshEnabled = true;
        @Positive
        private long refreshIntervalMs = 300000;
        @Positive
        private int lookbackHours = 72;
        @Positive
        private int scorecardLimit = 12;
        @Positive
        private int auditLimit = 50;
    }

    @Data
    public static class Training {
        /** 是否允许管理员人工发起受控离线训练。 */
        private boolean enabled = false;
        /** 受控训练产物根目录，相对仓库根目录。 */
        private String artifactRoot = "var/model-training";
        /** 单次训练的最长执行时间。 */
        private long timeoutMs = 300000;
        /** 分布式训练所有权租约；由 MySQL DB time 判定。 */
        private long leaseDurationMs = 120000;
        /** 真实标签快照最低样本量。 */
        private int minSamples = 5000;
        /** 单次训练读取的最大样本量。 */
        private int maxSamples = 50000;
        /** 允许的回看天数下限。 */
        private int minLookbackDays = 7;
        /** 允许的回看天数上限。 */
        private int maxLookbackDays = 180;
        /** 候选注册的最低测试准确率。 */
        private double minAccuracy = 0.50d;
    }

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
        private int minPromotionSampleCount = 20;
        private double minPromotionHitRate = 55.0d;
        private double minPromotionAlignedReturnBps = 5.0d;
        private double promotionMarginBps = 3.0d;
    }
}
