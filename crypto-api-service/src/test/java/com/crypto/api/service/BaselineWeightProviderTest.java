package com.crypto.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BaselineWeightProviderTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void applyWeightsShouldAcceptMatchingFeaturePreprocessingVersion() throws Exception {
        BaselineWeightProvider provider = new BaselineWeightProvider();

        boolean applied = provider.applyWeights(objectMapper.readTree("""
                {
                  "version": "test-v2",
                  "featurePreprocessingVersion": "signal-feature-preprocess-v2",
                  "linearWeights": {
                    "normalizedRsi": 0.11,
                    "normalizedMacd": 0.22,
                    "normalizedVol": -0.33,
                    "trendBias": 0.44
                  },
                  "bias": 0.55
                }
                """));

        assertTrue(applied);
        assertEquals("test-v2", provider.getVersion());
        assertEquals(SignalFeaturePreprocessor.SCHEMA_VERSION, provider.getFeaturePreprocessingVersion());
        assertEquals(0.11d, provider.getWeightRsi());
        assertEquals(0.22d, provider.getWeightMacd());
        assertEquals(-0.33d, provider.getWeightVol());
        assertEquals(0.44d, provider.getWeightTrend());
        assertEquals(0.55d, provider.getBias());
    }

    @Test
    void applyWeightsShouldRejectMismatchedFeaturePreprocessingVersion() throws Exception {
        BaselineWeightProvider provider = new BaselineWeightProvider();

        boolean applied = provider.applyWeights(objectMapper.readTree("""
                {
                  "version": "legacy-v1",
                  "featurePreprocessingVersion": "legacy-v1",
                  "linearWeights": {
                    "normalizedRsi": 9.0,
                    "normalizedMacd": 9.0,
                    "normalizedVol": 9.0,
                    "trendBias": 9.0
                  },
                  "bias": 9.0
                }
                """));

        assertFalse(applied);
        assertEquals("v1-hardcoded", provider.getVersion());
        assertEquals(SignalFeaturePreprocessor.SCHEMA_VERSION, provider.getFeaturePreprocessingVersion());
        assertEquals(0.6d, provider.getWeightRsi());
        assertEquals(0.9d, provider.getWeightMacd());
        assertEquals(-0.3d, provider.getWeightVol());
        assertEquals(1.0d, provider.getWeightTrend());
        assertEquals(0.0d, provider.getBias());
    }
}
