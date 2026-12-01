package com.crypto.api.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SignalFeaturePreprocessorTest {

    @Test
    void sharedContractFixesTheSpecificationAndEveryValidVector() throws Exception {
        try (var stream = getClass().getResourceAsStream("/contracts/signal-feature-contract.json")) {
            var fixture = new com.fasterxml.jackson.databind.ObjectMapper().readTree(stream);
            String expectedDigest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(fixture.get("specification").asText().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            assertEquals(expectedDigest, SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST);
            for (var row : fixture.get("cases")) {
                var actual = SignalFeaturePreprocessor.fromRaw(row.get("rsi").asDouble(), row.get("macdRatio").asDouble(),
                        row.get("volatility").asDouble(), row.get("trend").asText());
                var expected = row.get("expected");
                assertArrayEquals(new double[]{expected.get(0).asDouble(), expected.get(1).asDouble(),
                                expected.get(2).asDouble(), expected.get(3).asDouble()},
                        new double[]{actual.normalizedRsi(), actual.normalizedMacdRatio(), actual.normalizedRealizedVolatility(), actual.trendBias()}, 1e-12);
            }
        }
    }

    @Test
    void shouldMatchTrainingScriptGoldenVector() {
        SignalFeaturePreprocessor.FeatureVector vector =
                SignalFeaturePreprocessor.fromRaw(60.0d, 0.01d, 0.04d, "BULLISH");

        assertEquals(0.6224593312d, vector.normalizedRsi(), 1e-9);
        assertEquals(0.9640275801d, vector.normalizedMacdRatio(), 1e-9);
        assertEquals(0.6666666667d, vector.normalizedRealizedVolatility(), 1e-9);
        assertEquals(0.5d, vector.trendBias(), 1e-9);
        assertArrayEquals(new float[] {
                0.62245935f,
                0.9640276f,
                0.6666667f,
                0.5f
        }, vector.toFloatArray(), 1e-7f);
    }

    @Test
    void shouldPreserveMeasuredFlatInputsAndRejectInvalidMeasurements() {
        SignalFeaturePreprocessor.FeatureVector vector =
                SignalFeaturePreprocessor.fromRaw(50.0d, 0.0d, 0.0d, "FLAT");

        assertEquals(0.5d, vector.normalizedRsi(), 1e-9);
        assertEquals(0.0d, vector.normalizedMacdRatio(), 1e-9);
        assertEquals(0.0d, vector.normalizedRealizedVolatility(), 1e-9);
        assertEquals(0.0d, vector.trendBias(), 1e-9);
        assertThrows(IllegalArgumentException.class, () -> SignalFeaturePreprocessor.normalizeRsi(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> SignalFeaturePreprocessor.normalizeRsi(101.0d));
        assertThrows(IllegalArgumentException.class, () -> SignalFeaturePreprocessor.normalizeMacdRatio(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> SignalFeaturePreprocessor.normalizeRealizedVolatility(-1.0d));
        assertThrows(IllegalArgumentException.class, () -> SignalFeaturePreprocessor.trendBias("unknown"));
    }
}
