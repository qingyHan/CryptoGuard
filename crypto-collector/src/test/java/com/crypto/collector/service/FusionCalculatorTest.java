package com.crypto.collector.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

class FusionCalculatorTest {

    @Test
    void weightedMedianShouldReturnMiddleWhenEqualWeights() {
        List<FusionCalculator.WeightedPrice> quotes = List.of(
                new FusionCalculator.WeightedPrice(new BigDecimal("100"), new BigDecimal("1")),
                new FusionCalculator.WeightedPrice(new BigDecimal("101"), new BigDecimal("1")),
                new FusionCalculator.WeightedPrice(new BigDecimal("102"), new BigDecimal("1"))
        );
        BigDecimal median = FusionCalculator.weightedMedianPrice(quotes);
        Assertions.assertEquals(new BigDecimal("101"), median);
    }

    @Test
    void weightedMedianShouldFavorHeavierWeight() {
        List<FusionCalculator.WeightedPrice> quotes = List.of(
                new FusionCalculator.WeightedPrice(new BigDecimal("100"), new BigDecimal("10")),
                new FusionCalculator.WeightedPrice(new BigDecimal("110"), new BigDecimal("1")),
                new FusionCalculator.WeightedPrice(new BigDecimal("120"), new BigDecimal("1"))
        );
        BigDecimal median = FusionCalculator.weightedMedianPrice(quotes);
        Assertions.assertEquals(new BigDecimal("100"), median);
    }
}
