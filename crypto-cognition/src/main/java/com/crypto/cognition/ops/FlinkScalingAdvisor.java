package com.crypto.cognition.ops;

import com.crypto.common.exception.InvalidRequestParameterException;
import com.crypto.common.utils.DateTimeUtil;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Flink 预测性智能化扩缩容顾问组件
 *
 * <p>基于 Kafka 分区延迟（Lag）、数据流入速率（Ingestion Rate）以及未来的宏观财经日历事件，
 * 预测未来 30 分钟的流量峰值，计算出推荐的 Flink 并行度及每个 TaskManager 的插槽（Slot）配置，
 * 提供前瞻性的弹性伸缩建议以保证高吞吐和低延迟。</p>
 *
 */
@Slf4j
@Service
public class FlinkScalingAdvisor {

    private static final double BASE_PROCESSING_CAPACITY_PER_SLOT = 1500.0; // 单个 Slot 每秒基础处理能力 (1500 events/sec)
    private static final double MAX_SAFE_CPU_THRESHOLD = 80.0; // CPU 安全阈值 (80%)
    private static final double HEAVY_LAG_THRESHOLD = 50000.0; // 严重延迟累积阈值 (50000条)
    private static final int MAX_PARALLELISM = 64;
    private static final int MAX_SLOTS_PER_TASK_MANAGER = 64;

    /**
     * 根据实时指标与宏观事件计算 Flink 预测性扩缩容建议
     *
     * @param metrics 当前流式指标
     * @param events 宏观财经日历事件列表
     * @param currentParallelism 当前 Flink 任务并行度
     * @param slotsPerTaskManager 每个 TaskManager 的插槽数
     * @return 扩缩容配置建议
     */
    public ScalingSuggestion suggestScaling(
            ScalingMetrics metrics,
            List<MacroCalendarEvent> events,
            int currentParallelism,
            int slotsPerTaskManager) {

        validateInputs(metrics, currentParallelism, slotsPerTaskManager);

        log.info("Flink Scaling Advisor analyzing metrics: lag={}, rate={}, cpu={}, currentParallelism={}",
                metrics.getCurrentLag(), metrics.getIngestionRate(), metrics.getCpuUsage(), currentParallelism);

        LocalDateTime now = DateTimeUtil.nowUtc();
        double multiplier = 1.0;
        String macroImpactReason = "";

        // 1. 扫描未来 30 分钟内是否有高波动性财经事件
        if (events != null) {
            for (MacroCalendarEvent event : events) {
                if (event == null) {
                    continue;
                }
                if (!Double.isFinite(event.getVolatilityImpact()) || event.getVolatilityImpact() < 0) {
                    throw new InvalidRequestParameterException("event volatilityImpact must be a finite non-negative number");
                }
                if (event.getEventTime() == null) {
                    continue;
                }
                if (event.getEventTime().isAfter(now) && event.getEventTime().isBefore(now.plusMinutes(30))) {
                    if (event.getVolatilityImpact() > multiplier) {
                        multiplier = event.getVolatilityImpact();
                        macroImpactReason = String.format("未来 30 分钟内即将发生重大事件 [%s]，流量预计放大 %.1f 倍。",
                                event.getEventName(), event.getVolatilityImpact());
                    }
                }
            }
        }

        // 2. 预测未来 30 分钟的流量峰值 (考虑事件放大系数)
        double predictedPeakRate = metrics.getIngestionRate() * multiplier;

        // 3. 计算当前 Flink 任务的处理上限能力
        double currentProcessingCapacity = currentParallelism * BASE_PROCESSING_CAPACITY_PER_SLOT;

        // 4. 估算未来 30 分钟的延迟趋势累积
        // 净流入速率 = 预测流入速率 - 当前处理上限
        double netIngestionRate = predictedPeakRate - currentProcessingCapacity;
        double projectedLag30Min = metrics.getCurrentLag();
        if (netIngestionRate > 0) {
            projectedLag30Min += netIngestionRate * Duration.ofMinutes(30).toSeconds();
        } else {
            // 如果处理能力富余，尝试消解现有 lag
            projectedLag30Min = Math.max(0, projectedLag30Min + netIngestionRate * Duration.ofMinutes(30).toSeconds());
        }

        // 5. 扩缩容决策引擎
        int recommendedParallelism = currentParallelism;
        String decisionReason;

        if (predictedPeakRate > currentProcessingCapacity || projectedLag30Min > HEAVY_LAG_THRESHOLD || metrics.getCpuUsage() > MAX_SAFE_CPU_THRESHOLD) {
            // 需要扩容 Scale-Up
            // 计算需要的总 Slot 数量以承载流量峰值并消化现有延迟
            double targetCapacity = predictedPeakRate * 1.2; // 预留 20% 安全冗余
            if (projectedLag30Min > HEAVY_LAG_THRESHOLD) {
                // 如果积压严重，增加额外的处理吞吐以期望在 10 分钟内消解积压
                double lagResolutionRate = (projectedLag30Min - HEAVY_LAG_THRESHOLD) / 600.0;
                targetCapacity += lagResolutionRate;
            }

            recommendedParallelism = (int) Math.ceil(targetCapacity / BASE_PROCESSING_CAPACITY_PER_SLOT);
            // 限制并行度，避免无限膨胀
            recommendedParallelism = alignParallelism(
                    Math.max(recommendedParallelism, currentParallelism + 1), slotsPerTaskManager);

            decisionReason = String.format("系统面临过载风险！预测峰值吞吐 %.1f/s 超过当前上限 %.1f/s。%s预计30分钟积压量达 %.0f 条。建议扩容并行度以维持健康指标。",
                    predictedPeakRate, currentProcessingCapacity, macroImpactReason, projectedLag30Min);
        } else if (predictedPeakRate < currentProcessingCapacity * 0.4 && metrics.getCurrentLag() < 1000 && currentParallelism > slotsPerTaskManager) {
            // 可以缩容 Scale-Down
            int minParallelism = slotsPerTaskManager; // 至少保留一个 TaskManager 的所有 slots
            recommendedParallelism = (int) Math.ceil((predictedPeakRate * 1.5) / BASE_PROCESSING_CAPACITY_PER_SLOT);
            recommendedParallelism = Math.max(minParallelism, recommendedParallelism);
            recommendedParallelism = alignParallelism(recommendedParallelism, slotsPerTaskManager);

            if (recommendedParallelism < currentParallelism) {
                decisionReason = String.format("系统资源处于低负载浪费状态。当前预测峰值 %.1f/s 显著低于当前处理上限的 40%%。建议缩容以节省硬件开销。",
                        predictedPeakRate);
            } else {
                recommendedParallelism = currentParallelism;
                decisionReason = "当前负载健康，资源配置合理，维持现有并行度。";
            }
        } else {
            decisionReason = "系统当前性能与水位均处于安全区间，无需触发扩缩容操作。";
        }

        log.info("Scaling decision: current={}, recommended={}, reason={}", currentParallelism, recommendedParallelism, decisionReason);

        return ScalingSuggestion.builder()
                .currentParallelism(currentParallelism)
                .recommendedParallelism(recommendedParallelism)
                .recommendedSlotsPerTaskManager(slotsPerTaskManager)
                .reason(decisionReason)
                .predictionPeakRate(predictedPeakRate)
                .triggerTime(now)
                .build();
    }

    private void validateInputs(ScalingMetrics metrics, int currentParallelism, int slotsPerTaskManager) {
        if (metrics == null) {
            throw new InvalidRequestParameterException("metrics are required");
        }
        if (currentParallelism <= 0 || currentParallelism > MAX_PARALLELISM
                || slotsPerTaskManager <= 0
                || slotsPerTaskManager > MAX_SLOTS_PER_TASK_MANAGER) {
            throw new InvalidRequestParameterException(
                    "parallelism must be between 1 and 64 and slotsPerTaskManager must be between 1 and 64");
        }
        if (metrics.getCurrentLag() < 0 || !Double.isFinite(metrics.getIngestionRate())
                || metrics.getIngestionRate() < 0 || !Double.isFinite(metrics.getCpuUsage())
                || metrics.getCpuUsage() < 0 || metrics.getCpuUsage() > 100) {
            throw new InvalidRequestParameterException("lag, ingestionRate and cpuUsage must be within valid ranges");
        }
    }

    private int alignParallelism(int candidate, int slotsPerTaskManager) {
        int capped = Math.min(MAX_PARALLELISM, Math.max(1, candidate));
        int roundedUp = ((capped + slotsPerTaskManager - 1) / slotsPerTaskManager) * slotsPerTaskManager;
        if (roundedUp <= MAX_PARALLELISM) {
            return Math.max(slotsPerTaskManager, roundedUp);
        }
        // 插槽数不能整除硬上限时保留硬上限；并行度不要求是单个 TaskManager
        // 的整倍数，降到较小倍数会把过载建议错误地变成缩容建议。
        return MAX_PARALLELISM;
    }

    /**
     * 流式作业性能与系统指标实体类
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ScalingMetrics {
        /** 当前分区延迟积压量 */
        private long currentLag;
        /** 当前流入速率 (events/sec) */
        private double ingestionRate;
        /** Flink 宿主机当前平均 CPU 使用率 (%) */
        private double cpuUsage;
    }

    /**
     * 宏观财经事件实体类
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MacroCalendarEvent {
        /** 事件名称 (如: "CPI通胀数据公布") */
        private String eventName;
        /** 事件预计发生时间；项目内统一按 UTC 解释，API 调用方应发送 UTC date-time。 */
        private LocalDateTime eventTime;
        /** 流量放大波动系数因子 (如: 1.5, 3.0) */
        private double volatilityImpact;
    }

    /**
     * 弹性扩缩容建议实体类
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ScalingSuggestion {
        /** 当前并行度 */
        private int currentParallelism;
        /** 推荐新并行度 */
        private int recommendedParallelism;
        /** 推荐 TaskManager Slot数配置 */
        private int recommendedSlotsPerTaskManager;
        /** 扩缩决策依据理由 */
        private String reason;
        /** 预测未来30分钟的峰值流入速率 */
        private double predictionPeakRate;
        /** 顾问决策生成时间 */
        private LocalDateTime triggerTime;
    }
}
