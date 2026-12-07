package com.crypto.cognition.cep;

import com.crypto.cognition.port.outbound.CepHistoryReader;
import com.crypto.common.cep.CepMetricObservation;
import com.crypto.common.cep.CepMetricSeries;
import com.crypto.common.cep.CepRuleDefinition;
import com.crypto.common.exception.InvalidRequestParameterException;
import com.crypto.common.utils.DateTimeUtil;
import lombok.Builder;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** 冻结 canonical 历史快照的有限回放；不把事后修订数据当作线上已见事实。 */
@Service
public class CepRuleDryRunService {
    private static final int REPLAY_DAYS = 30;
    private static final double HIGH_FREQUENCY_PER_DAY = 24.0;
    private final CepHistoryReader historyReader;
    private final Clock clock;

    @Autowired
    public CepRuleDryRunService(CepHistoryReader historyReader) {
        this(historyReader, Clock.systemUTC());
    }

    CepRuleDryRunService(CepHistoryReader historyReader, Clock clock) {
        this.historyReader = historyReader;
        this.clock = clock;
    }

    public enum ReplayStatus {
        INSUFFICIENT_DATA, INCOMPLETE_DATA, NO_MATCHES, HIGH_FREQUENCY, ADVISORY_PASS
    }

    @Data
    @Builder
    public static class CepDryRunResult {
        private String ruleName;
        private String symbol;
        private String interval;
        private int schemaVersion;
        private int totalTriggers;
        private Double triggerFrequencyPerDay;
        private List<String> matchedTimes;
        private String diagnostics;
        private ReplayStatus status;
        private String engine;
        private int sampleBars;
        private int unknownBars;
        private Map<CepMetricObservation.Status, Integer> unknownReasons;
        private double observedDays;
        private List<String> limitations;
    }

    public CepDryRunResult dryRun(String compiledRuleJson) {
        CepRuleDefinition rule;
        try {
            rule = CepRuleDefinition.parse(compiledRuleJson);
        } catch (IllegalArgumentException invalidRule) {
            throw new InvalidRequestParameterException("规则定义无效");
        }
        long cadenceMs = rule.intervalMinutes() * 60_000L;
        long closedEnd = Math.floorDiv(clock.millis(), cadenceMs) * cadenceMs;
        LocalDateTime until = utc(closedEnd);
        LocalDateTime start = until.minusDays(REPLAY_DAYS);
        long startMs = DateTimeUtil.utcDateTimeToInstant(start).toEpochMilli();
        int warmup = rule.requiredHistoryMinutes() + (rule.sequenceWindowMinutes() == null ? 0 : rule.sequenceWindowMinutes());
        LocalDateTime historyStart = start.minusMinutes(warmup);
        long historyStartMs = DateTimeUtil.utcDateTimeToInstant(historyStart).toEpochMilli();
        List<CepMetricSeries.Bar> bars = historyReader.read(rule, historyStart, until);
        CepMetricSeries series = new CepMetricSeries(bars, rule.intervalMinutes());
        List<CepRuleDefinition.Condition> conditions = rule.steps().stream().flatMap(step -> step.conditions().stream()).toList();
        List<String> matched = new ArrayList<>();
        ArrayDeque<Long> pendingStarts = new ArrayDeque<>();
        Map<CepMetricObservation.Status, Integer> unknownReasons = new EnumMap<>(CepMetricObservation.Status.class);
        int samples = 0;
        int unknownBars = 0;
        for (int index = 0; index < series.size(); index++) {
            CepMetricSeries.Bar bar = bars.get(index);
            if (bar.openTimeMs() >= closedEnd || bar.openTimeMs() < historyStartMs) {
                throw new IllegalStateException("CEP history reader returned data outside the closed replay range");
            }
            long time = series.endTimeMs(index);
            List<CepMetricObservation> observations = new ArrayList<>(conditions.size());
            boolean unknown = false;
            boolean inReplay = bar.openTimeMs() >= startMs;
            for (CepRuleDefinition.Condition condition : conditions) {
                CepMetricObservation observation = series.observe(index, condition);
                observations.add(observation);
                if (observation.getStatus() != CepMetricObservation.Status.AVAILABLE) {
                    unknown = true;
                    if (inReplay) unknownReasons.merge(observation.getStatus(), 1, Integer::sum);
                }
            }
            if (inReplay) {
                samples++;
                if (unknown) unknownBars++;
            }
            boolean first = matches(rule.steps().getFirst(), observations, 0);
            boolean triggered;
            if (rule.steps().size() == 1) {
                triggered = first;
            } else {
                long limitMs = rule.sequenceWindowMinutes() * 60_000L;
                // Flink within 的事件跨度边界为严格小于；同一根不能先后消费两步。
                while (!pendingStarts.isEmpty() && time - pendingStarts.getFirst() >= limitMs) pendingStarts.removeFirst();
                boolean second = matches(rule.steps().get(1), observations, rule.steps().getFirst().conditions().size());
                triggered = !pendingStarts.isEmpty() && second;
                // 已完成匹配的事件不再用于后续重叠序列。
                if (triggered) pendingStarts.clear();
                else if (first) pendingStarts.addLast(time);
            }
            if (triggered && inReplay) matched.add(DateTimeUtil.format(utc(time)));
        }
        double observedDays = samples * rule.intervalMinutes() / 1440.0;
        double frequency = observedDays == 0 ? 0 : matched.size() / observedDays;
        ReplayStatus status;
        String diagnostics;
        if (samples == 0) {
            status = ReplayStatus.INSUFFICIENT_DATA;
            diagnostics = "没有可用于评估的已闭合 K 线，无法判断规则质量。";
        } else if (unknownBars > 0) {
            status = ReplayStatus.INCOMPLETE_DATA;
            diagnostics = "部分指标因历史不足、缺根或无效基线而未知；匹配数只代表可计算事件，不能当作完整触发率。";
        } else if (matched.isEmpty()) {
            status = ReplayStatus.NO_MATCHES;
            diagnostics = "观测数据没有匹配事件；这不等同于漏报，仍需结合已标注事件评估。";
        } else if (frequency > HIGH_FREQUENCY_PER_DAY) {
            status = ReplayStatus.HIGH_FREQUENCY;
            diagnostics = "按实际可读 K 线覆盖时间折算的匹配频率较高，需评估告警疲劳；此结果不构成发布准入。";
        } else {
            status = ReplayStatus.ADVISORY_PASS;
            diagnostics = "在可读数据中观测到匹配，频率未越过提示阈值；此结果不构成生产验证。";
        }
        return CepDryRunResult.builder().ruleName(rule.ruleName()).symbol(rule.symbol()).interval(rule.interval())
                .schemaVersion(CepRuleDefinition.SCHEMA_VERSION).totalTriggers(matched.size())
                .triggerFrequencyPerDay(unknownBars > 0 || samples == 0 ? null : frequency)
                .matchedTimes(List.copyOf(matched)).diagnostics(diagnostics).status(status)
                .engine("DETERMINISTIC_IR_V2_APPROXIMATION").sampleBars(samples).unknownBars(unknownBars)
                .unknownReasons(Map.copyOf(unknownReasons)).observedDays(observedDays)
                .limitations(List.of("使用最新版本的历史 K 线，可能包含线上当时尚未看到的修订。",
                        "从有限预热数据的空序列状态开始，不能恢复线上 NFA 的既有状态。",
                        "不重现消息到达、水位、迟到分流、故障恢复与真实告警投递。"))
                .build();
    }

    private static boolean matches(CepRuleDefinition.Step step, List<CepMetricObservation> observations, int offset) {
        for (int i = 0; i < step.conditions().size(); i++) {
            if (!observations.get(offset + i).matches(step.conditions().get(i))) return false;
        }
        return true;
    }

    private static LocalDateTime utc(long millis) {
        return LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), ZoneOffset.UTC);
    }
}
