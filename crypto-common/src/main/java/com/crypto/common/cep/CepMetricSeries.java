package com.crypto.common.cep;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.crypto.common.cep.CepMetricObservation.Status.*;

/** 已闭合标准 K 线的有序快照。前缀量与滑窗极值避免历史评估逐窗重复扫描。 */
public final class CepMetricSeries {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private final List<Bar> bars;
    private final long cadenceMs;
    private final BigDecimal[] cumulativeVolume;
    private final int[] gaps;
    private final int[] invalidValues;
    private final int[] unaligned;
    private final Map<Integer, Extremes> extremesByWidth = new HashMap<>();

    public CepMetricSeries(List<Bar> bars, int intervalMinutes) {
        if (intervalMinutes < 1) {
            throw new IllegalArgumentException("positive CEP interval is required");
        }
        this.bars = List.copyOf(bars);
        cadenceMs = intervalMinutes * 60_000L;
        int size = bars.size();
        cumulativeVolume = new BigDecimal[size + 1];
        cumulativeVolume[0] = BigDecimal.ZERO;
        gaps = new int[size + 1];
        invalidValues = new int[size + 1];
        unaligned = new int[size + 1];
        for (int i = 0; i < size; i++) {
            Bar bar = bars.get(i);
            if (i > 0 && bar.openTimeMs() <= bars.get(i - 1).openTimeMs()) {
                throw new IllegalArgumentException("CEP history must be strictly ordered and deduplicated");
            }
            boolean validVolume = bar.volume() != null && bar.volume().signum() >= 0;
            cumulativeVolume[i + 1] = cumulativeVolume[i].add(validVolume ? bar.volume() : BigDecimal.ZERO);
            gaps[i + 1] = gaps[i] + (i > 0 && bar.openTimeMs() - bars.get(i - 1).openTimeMs() != cadenceMs ? 1 : 0);
            unaligned[i + 1] = unaligned[i] + (Math.floorMod(bar.openTimeMs(), cadenceMs) == 0 ? 0 : 1);
            invalidValues[i + 1] = invalidValues[i] + (bar.validPrices() && validVolume ? 0 : 1);
        }
    }

    public int size() {
        return bars.size();
    }

    public long endTimeMs(int index) {
        return Math.addExact(bars.get(index).openTimeMs(), cadenceMs);
    }

    public CepMetricObservation observe(int index, CepRuleDefinition.Condition condition) {
        if (index < 0 || index >= bars.size()) {
            throw new IllegalArgumentException("CEP observation index is outside history");
        }
        boolean volume = condition.conditionType() == CepRuleDefinition.ConditionType.VOLUME_ANOMALY;
        int width = condition.observationWindowMinutes() == null ? 1
                : Math.toIntExact(condition.observationWindowMinutes() * 60_000L / cadenceMs);
        if (width < 1 || condition.observationWindowMinutes() != null
                && condition.observationWindowMinutes() * 60_000L % cadenceMs != 0) {
            throw new IllegalArgumentException("CEP observation window must align with the data interval");
        }
        int from = index - width * (volume ? 2 : 1) + 1;
        long end = endTimeMs(index);
        long start = end - width * (volume ? 2L : 1L) * cadenceMs;
        if (from < 0) {
            boolean knownGap = bars.getFirst().openTimeMs() <= start || gaps[index + 1] > 0 || unaligned[index + 1] > 0;
            return CepMetricObservation.unknown(knownGap ? GAP : INSUFFICIENT_HISTORY, start, end);
        }
        if (gaps[index + 1] != gaps[from + 1] || unaligned[index + 1] != unaligned[from]) {
            return CepMetricObservation.unknown(GAP, start, end);
        }
        if (invalidValues[index + 1] != invalidValues[from]) {
            return CepMetricObservation.unknown(INVALID_VALUE, start, end);
        }
        Bar first = bars.get(from);
        Bar last = bars.get(index);
        BigDecimal numerator;
        BigDecimal denominator;
        switch (condition.conditionType()) {
            case PRICE_ABOVE, PRICE_BELOW -> {
                numerator = last.close();
                denominator = BigDecimal.ONE;
            }
            case PRICE_SPIKE -> {
                numerator = last.close().subtract(first.open()).multiply(HUNDRED);
                denominator = first.open();
            }
            case PRICE_DROP -> {
                numerator = first.open().subtract(last.close()).multiply(HUNDRED);
                denominator = first.open();
            }
            case VOLATILITY_ANOMALY -> {
                Extremes extremes = extremesByWidth.computeIfAbsent(width, this::extremes);
                numerator = extremes.high()[index].subtract(extremes.low()[index]).multiply(HUNDRED);
                denominator = first.open();
            }
            case VOLUME_ANOMALY -> {
                int middle = from + width;
                denominator = cumulativeVolume[middle].subtract(cumulativeVolume[from]);
                numerator = cumulativeVolume[index + 1].subtract(cumulativeVolume[middle]);
            }
            default -> throw new IllegalArgumentException("unsupported CEP observation");
        }
        if (denominator.signum() == 0) {
            return CepMetricObservation.unknown(ZERO_BASELINE, start, end);
        }
        return new CepMetricObservation(AVAILABLE, numerator, denominator, start, end);
    }

    private Extremes extremes(int width) {
        BigDecimal[] high = new BigDecimal[bars.size()];
        BigDecimal[] low = new BigDecimal[bars.size()];
        ArrayDeque<Integer> highs = new ArrayDeque<>();
        ArrayDeque<Integer> lows = new ArrayDeque<>();
        for (int i = 0; i < bars.size(); i++) {
            while (!highs.isEmpty() && highs.getFirst() <= i - width) highs.removeFirst();
            while (!lows.isEmpty() && lows.getFirst() <= i - width) lows.removeFirst();
            Bar bar = bars.get(i);
            if (bar.high() != null) {
                while (!highs.isEmpty() && bars.get(highs.getLast()).high().compareTo(bar.high()) <= 0) highs.removeLast();
                highs.addLast(i);
            }
            if (bar.low() != null) {
                while (!lows.isEmpty() && bars.get(lows.getLast()).low().compareTo(bar.low()) >= 0) lows.removeLast();
                lows.addLast(i);
            }
            high[i] = highs.isEmpty() ? null : bars.get(highs.getFirst()).high();
            low[i] = lows.isEmpty() ? null : bars.get(lows.getFirst()).low();
        }
        return new Extremes(high, low);
    }

    private record Extremes(BigDecimal[] high, BigDecimal[] low) { }

    public record Bar(long openTimeMs, BigDecimal open, BigDecimal high, BigDecimal low,
                      BigDecimal close, BigDecimal volume) {
        private boolean validPrices() {
            return open != null && high != null && low != null && close != null
                    && open.signum() > 0 && high.signum() > 0 && low.signum() > 0 && close.signum() > 0
                    && high.compareTo(open) >= 0 && high.compareTo(close) >= 0
                    && low.compareTo(open) <= 0 && low.compareTo(close) <= 0 && high.compareTo(low) >= 0;
        }
    }
}
