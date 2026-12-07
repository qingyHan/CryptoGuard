package com.crypto.cognition.ops;

import com.crypto.common.exception.InvalidRequestParameterException;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * FlinkScalingAdvisor 单元测试类
 *
 */
public class FlinkScalingAdvisorTest {

    private FlinkScalingAdvisor advisor;

    @BeforeEach
    public void setUp() {
        advisor = new FlinkScalingAdvisor();
    }

    @Test
    public void suggestScaling_负载处于健康水位_推荐维持现有并行度() {
        // Arrange
        FlinkScalingAdvisor.ScalingMetrics metrics = FlinkScalingAdvisor.ScalingMetrics.builder()
                .currentLag(500L)
                .ingestionRate(3000.0) // 3000/s, which is >= 0.4 * 6000 capacity, so no scale-down
                .cpuUsage(45.0)
                .build();

        int currentParallelism = 4; // 处理能力上限 = 4 * 1500 = 6000/s
        int slotsPerTaskManager = 2;

        // Act
        FlinkScalingAdvisor.ScalingSuggestion suggestion = advisor.suggestScaling(
                metrics, new ArrayList<>(), currentParallelism, slotsPerTaskManager
        );

        // Assert
        assertNotNull(suggestion);
        assertEquals(currentParallelism, suggestion.getRecommendedParallelism());
        assertTrue(suggestion.getReason().contains("系统当前性能与水位均处于安全区间"));
    }

    @Test
    public void suggestScaling_即将发生宏观重磅财经事件_推荐提前扩容() {
        // Arrange
        FlinkScalingAdvisor.ScalingMetrics metrics = FlinkScalingAdvisor.ScalingMetrics.builder()
                .currentLag(1000L)
                .ingestionRate(3000.0) // 3000/s，接近当前上限 4 * 1500 = 6000/s
                .cpuUsage(60.0)
                .build();

        int currentParallelism = 4;
        int slotsPerTaskManager = 2;

        // 模拟 15 分钟后有美联储加息决议事件，流量预计放大 2.5 倍
        List<FlinkScalingAdvisor.MacroCalendarEvent> events = List.of(
                FlinkScalingAdvisor.MacroCalendarEvent.builder()
                        .eventName("美联储加息决议公布")
                        // MacroCalendarEvent 使用项目统一的 UTC LocalDateTime 语义；
                        // 测试不得依赖 Windows 主机时区（当前环境为 Asia/Shanghai）。
                        .eventTime(DateTimeUtil.nowUtc().plusMinutes(15))
                        .volatilityImpact(2.5)
                        .build()
        );

        // Act
        FlinkScalingAdvisor.ScalingSuggestion suggestion = advisor.suggestScaling(
                metrics, events, currentParallelism, slotsPerTaskManager
        );

        // Assert
        assertNotNull(suggestion);
        // 预测流量 = 3000 * 2.5 = 7500/s， 目标处理上限 = 7500 * 1.2 = 9000/s
        // 由于积压严重 (30分钟累计延迟极高)，为了尽快在10分钟内消解积压，需推荐更高的并行度 10
        assertTrue(suggestion.getRecommendedParallelism() > currentParallelism);
        assertEquals(10, suggestion.getRecommendedParallelism());
        assertTrue(suggestion.getReason().contains("流量预计放大 2.5 倍"));
        assertTrue(suggestion.getReason().contains("系统面临过载风险"));
    }

    @Test
    public void suggestScaling_检测到严重分区积压Lag_推荐快速扩容以消解积压() {
        // Arrange
        FlinkScalingAdvisor.ScalingMetrics metrics = FlinkScalingAdvisor.ScalingMetrics.builder()
                .currentLag(80000L) // 严重积压，超过 50000 阈值
                .ingestionRate(7000.0) // Ingest is 7000/s, which is > 6000 capacity, triggering scale-up
                .cpuUsage(75.0)
                .build();

        int currentParallelism = 4; // 处理能力上限 = 4 * 1500 = 6000/s
        int slotsPerTaskManager = 2;

        // Act
        FlinkScalingAdvisor.ScalingSuggestion suggestion = advisor.suggestScaling(
                metrics, null, currentParallelism, slotsPerTaskManager
        );

        // Assert
        assertNotNull(suggestion);
        assertTrue(suggestion.getRecommendedParallelism() > currentParallelism);
        assertTrue(suggestion.getReason().contains("系统面临过载风险"));
        assertTrue(suggestion.getReason().contains("预计30分钟积压量"));
    }

    @Test
    public void suggestScaling_超低负载运行_推荐缩容以节省硬件成本() {
        // Arrange
        FlinkScalingAdvisor.ScalingMetrics metrics = FlinkScalingAdvisor.ScalingMetrics.builder()
                .currentLag(10L)
                .ingestionRate(400.0) // 极低流入
                .cpuUsage(15.0)
                .build();

        int currentParallelism = 8; // 当前并行度 8
        int slotsPerTaskManager = 2;

        // Act
        FlinkScalingAdvisor.ScalingSuggestion suggestion = advisor.suggestScaling(
                metrics, null, currentParallelism, slotsPerTaskManager
        );

        // Assert
        assertNotNull(suggestion);
        assertTrue(suggestion.getRecommendedParallelism() < currentParallelism);
        assertEquals(2, suggestion.getRecommendedParallelism()); // 缩减到 2，是 slotsPerTaskManager(2) 的倍数
        assertTrue(suggestion.getReason().contains("系统资源处于低负载浪费状态"));
    }

    @Test
    void suggestScaling_拒绝无效容量输入() {
        FlinkScalingAdvisor.ScalingMetrics metrics = FlinkScalingAdvisor.ScalingMetrics.builder()
                .currentLag(0L)
                .ingestionRate(100.0)
                .cpuUsage(20.0)
                .build();

        assertThrows(InvalidRequestParameterException.class,
                () -> advisor.suggestScaling(null, List.of(), 2, 1));
        assertThrows(InvalidRequestParameterException.class,
                () -> advisor.suggestScaling(metrics, List.of(), 2, 0));

        metrics.setCpuUsage(101.0);
        assertThrows(InvalidRequestParameterException.class,
                () -> advisor.suggestScaling(metrics, List.of(), 2, 1));

        metrics.setCpuUsage(20.0);
        metrics.setIngestionRate(Double.NaN);
        assertThrows(InvalidRequestParameterException.class,
                () -> advisor.suggestScaling(metrics, List.of(), 2, 1));

        FlinkScalingAdvisor.MacroCalendarEvent invalidEvent = FlinkScalingAdvisor.MacroCalendarEvent.builder()
                .eventTime(DateTimeUtil.nowUtc().plusMinutes(5))
                .volatilityImpact(Double.POSITIVE_INFINITY)
                .build();
        metrics.setIngestionRate(100.0);
        assertThrows(InvalidRequestParameterException.class,
                () -> advisor.suggestScaling(metrics, List.of(invalidEvent), 2, 1));

        FlinkScalingAdvisor.MacroCalendarEvent invalidEventWithoutTime = FlinkScalingAdvisor.MacroCalendarEvent.builder()
                .volatilityImpact(Double.NaN)
                .build();
        assertThrows(InvalidRequestParameterException.class,
                () -> advisor.suggestScaling(metrics, List.of(invalidEventWithoutTime), 2, 1));
    }

    @Test
    void suggestScaling_对齐插槽时不应突破并行度上限() {
        FlinkScalingAdvisor.ScalingMetrics metrics = FlinkScalingAdvisor.ScalingMetrics.builder()
                .currentLag(60_000L)
                .ingestionRate(100_000.0)
                .cpuUsage(95.0)
                .build();

        FlinkScalingAdvisor.ScalingSuggestion suggestion = advisor.suggestScaling(
                metrics, List.of(), 4, 48);

        assertEquals(64, suggestion.getRecommendedParallelism());
    }
}
