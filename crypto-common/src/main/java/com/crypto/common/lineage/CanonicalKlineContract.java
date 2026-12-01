package com.crypto.common.lineage;

import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.SymbolUtils;
import com.crypto.common.utils.DateTimeUtil;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.TreeMap;
import java.util.Objects;

/** 校验正式 K 线事件；仅用于展示的聚合对象可以没有来源修订。 */
public final class CanonicalKlineContract {

    private CanonicalKlineContract() {
    }

    public static void require(KlineData bar) {
        if (bar == null || !bar.isValid() || bar.getQuoteVolume() == null
                || !bar.getSymbol().equals(SymbolUtils.normalizeSymbol(bar.getSymbol()))) {
            throw new IllegalArgumentException("Canonical candle requires complete normalized measurements");
        }
        SourceRevision.requirePositive(bar.getSourceVersion());
        sourceInputs(bar);
    }

    /** 在分流前统一数值精度，使 Kafka 与 JDBC 使用相同的 K 线测量值。 */
    public static KlineData normalizeMeasurements(KlineData bar) {
        require(bar);
        KlineData normalized = bar.toBuilder()
                .open(decimal(bar.getOpen(), 18)).high(decimal(bar.getHigh(), 18))
                .low(decimal(bar.getLow(), 18)).close(decimal(bar.getClose(), 18))
                .volume(decimal(bar.getVolume(), 28)).quoteVolume(decimal(bar.getQuoteVolume(), 30)).build();
        require(normalized);
        return normalized;
    }

    public static Map<Long, Long> sourceInputs(KlineData bar) {
        long revision = SourceRevision.requirePositive(bar.getSourceVersion());
        long open = DateTimeUtil.utcDateTimeToTimestamp(Objects.requireNonNull(bar.getOpenTime()));
        if ("1m".equals(bar.getInterval())) {
            Map<Long, Long> single = Map.of(open, revision);
            if (bar.getSourceRevisions() != null && !single.equals(bar.getSourceRevisions())) {
                throw new IllegalArgumentException("Minute candle revision disagrees with its input identity");
            }
            return single;
        }
        Map<Long, Long> inputs = bar.getSourceRevisions();
        if (inputs == null || inputs.isEmpty() || bar.getCloseTime() == null) {
            throw new IllegalArgumentException("Derived candle requires constituent minute revisions");
        }
        long end = DateTimeUtil.utcDateTimeToTimestamp(bar.getCloseTime());
        long sum = 0;
        for (var input : inputs.entrySet()) {
            if (input.getKey() == null || input.getKey() < open || input.getKey() >= end
                    || input.getKey() % java.time.Duration.ofMinutes(1).toMillis() != 0) {
                throw new IllegalArgumentException("Derived candle input lies outside its window");
            }
            sum = Math.addExact(sum, SourceRevision.requirePositive(input.getValue()));
        }
        if (sum != revision) throw new IllegalArgumentException("Derived candle revision disagrees with its inputs");
        return Map.copyOf(inputs);
    }

    public static TreeMap<Long, Long> orderedSourceInputs(KlineData bar) {
        return new TreeMap<>(sourceInputs(bar));
    }

    private static BigDecimal decimal(BigDecimal value, int precision) {
        BigDecimal stored = value.setScale(8, RoundingMode.HALF_UP);
        if (stored.precision() > precision) {
            throw new IllegalArgumentException("Canonical candle exceeds storage precision");
        }
        return stored;
    }

    public static boolean replaces(KlineData existing, KlineData candidate) {
        require(candidate);
        if (existing == null) return true;
        require(existing);
        if (!Objects.equals(existing.getSymbol(), candidate.getSymbol())
                || !Objects.equals(existing.getInterval(), candidate.getInterval())
                || !Objects.equals(existing.getOpenTime(), candidate.getOpenTime())) {
            throw new IllegalArgumentException("Candle revisions must identify the same business window");
        }
        var current = sourceInputs(existing);
        var incoming = sourceInputs(candidate);
        if (current.equals(incoming)) {
            if (!sameMeasurements(existing, candidate)) {
                throw new IllegalStateException("One canonical candle revision has conflicting measurements");
            }
            return false;
        }
        if (dominates(incoming, current)) return true;
        if (dominates(current, incoming)) return false;
        throw new IllegalStateException("Candle inputs are incomparable; a converged revision is required");
    }

    private static boolean dominates(Map<Long, Long> candidate, Map<Long, Long> existing) {
        return existing.entrySet().stream().allMatch(entry -> candidate.containsKey(entry.getKey())
                && candidate.get(entry.getKey()) >= entry.getValue());
    }

    private static boolean sameMeasurements(KlineData left, KlineData right) {
        return Objects.equals(left.getSymbol(), right.getSymbol())
                && Objects.equals(left.getInterval(), right.getInterval())
                && Objects.equals(left.getOpenTime(), right.getOpenTime())
                && Objects.equals(left.getCloseTime(), right.getCloseTime())
                && sameNumber(left.getOpen(), right.getOpen()) && sameNumber(left.getHigh(), right.getHigh())
                && sameNumber(left.getLow(), right.getLow()) && sameNumber(left.getClose(), right.getClose())
                && sameNumber(left.getVolume(), right.getVolume())
                && sameNumber(left.getQuoteVolume(), right.getQuoteVolume())
                && Objects.equals(left.getTrades(), right.getTrades())
                && sourceInputs(left).equals(sourceInputs(right));
    }

    private static boolean sameNumber(BigDecimal left, BigDecimal right) {
        return left.compareTo(right) == 0;
    }
}
