package com.crypto.api.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SignalFeaturePreprocessorTest {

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
    void shouldUseNeutralDefaultsForInvalidOrFlatInputs() {
        SignalFeaturePreprocessor.FeatureVector vector =
                SignalFeaturePreprocessor.fromRaw(Double.NaN, Double.POSITIVE_INFINITY, -1.0d, "FLAT");

        assertEquals(0.5d, vector.normalizedRsi(), 1e-9);
        assertEquals(0.0d, vector.normalizedMacdRatio(), 1e-9);
        assertEquals(0.0d, vector.normalizedRealizedVolatility(), 1e-9);
        assertEquals(0.0d, vector.trendBias(), 1e-9);
    }
}
