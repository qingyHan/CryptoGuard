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
     * 基线模型版本，用于信号全链路追踪。
     */
    private String baselineModelVersion = "stat-v1.technical-v1";

    /**
     * 基线模型训练/校准窗口描述。
     */
    private String baselineTrainingWindow = "bootstrap-no-historical-data";

    /**
     * 基线模型产物 URI。
     */
    private String baselineArtifactUri = "classpath:models/baseline_weights.json";

    /**
     * 基线模型产物校验指纹。
     */
    private String baselineArtifactSha256 = "0fb97253360ddab08de92c43cdf4851b6b0f4c768344de1c431843ed4bfbbe76";

    /**
     * 基线模型训练数据集描述。
     */
    private String baselineTrainingDataset = "bootstrap://generate-signal-model.py";

    /**
     * Canary模型名称
     */
    private String canaryModelName = "dl-v1";

    /**
     * Canary模型版本，用于 ONNX/离线训练权重追踪。
     */
    private String canaryModelVersion = "dl-v1.onnx-v1";

    /**
     * Canary模型训练窗口描述。
     */
    private String canaryTrainingWindow = "bootstrap-no-historical-data";

    /**
     * Canary模型产物 URI。
     */
    private String canaryArtifactUri = "classpath:models/signal_model.onnx";

    /**
     * Canary模型产物校验指纹。
     */
    private String canaryArtifactSha256 = "8ca803046ec76d2e011383133941d4cd9c581e62d2bfb328b09656d7bf0b00d3";

    /**
     * Canary模型训练数据集描述。
     */
    private String canaryTrainingDataset = "bootstrap://generate-signal-model.py";

    /**
     * 特征集版本。
     */
    private String featureVersion = "technical-1m-v1";

    /**
     * 特征快照周期。
     */
    private List<String> featureTimeframes = List.of("1m", "5m", "15m", "1h");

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

    @Data
    public static class Training {
        /** 是否允许管理员人工发起受控离线训练。 */
        private boolean enabled = false;
        /** 固定训练 Python 解释器。 */
        private String pythonExecutable = "python3";
        /** 受控训练产物根目录，相对仓库根目录。 */
        private String artifactRoot = "var/model-training";
        /** 单次训练的最长执行时间。 */
        private long timeoutMs = 300000;
        /** 分布式训练所有权租约；由 MySQL DB time 判定。 */
        private long leaseDurationMs = 120000;
        /** 捕获训练输出的最大字节数。 */
        private int maxOutputBytes = 65536;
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
    }
}
