package com.crypto.collector.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;

/**
 * 融合价格计算器
 */
public final class FusionCalculator {

    private FusionCalculator() {
    }

    public static BigDecimal weightedMedianPrice(List<WeightedPrice> quotes) {
        if (quotes == null || quotes.isEmpty()) {
            return BigDecimal.ZERO;
        }
        List<WeightedPrice> sorted = new java.util.ArrayList<>(quotes);
        sorted.sort(Comparator.comparing(WeightedPrice::price));
        BigDecimal totalWeight = sorted.stream()
                .map(WeightedPrice::weight)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (totalWeight.compareTo(BigDecimal.ZERO) <= 0) {
            return sorted.get(sorted.size() - 1).price();
        }
        BigDecimal half = totalWeight.divide(new BigDecimal("2"), 8, RoundingMode.HALF_UP);
        BigDecimal cumulative = BigDecimal.ZERO;
        for (WeightedPrice quote : sorted) {
            cumulative = cumulative.add(quote.weight());
            if (cumulative.compareTo(half) >= 0) {
                return quote.price();
            }
        }
        return sorted.get(sorted.size() - 1).price();
    }

    public record WeightedPrice(BigDecimal price, BigDecimal weight) {
    }
}
