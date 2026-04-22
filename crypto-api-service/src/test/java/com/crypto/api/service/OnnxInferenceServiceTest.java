package com.crypto.api.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class OnnxInferenceServiceTest {

    @Test
    void initShouldLoadBundledSignalModelAndInferScore() {
        OnnxInferenceService service = new OnnxInferenceService();
        service.init();
        try {
            assertTrue(service.isReady(), "ONNX inference service should be ready when bundled model exists");
            float score = service.infer(new float[] {0.4f, 0.5f, 0.1f, 0.3f});
            assertTrue(score > 0.5f && score < 1.0f, "expected bullish score from starter model");
        } finally {
            service.shutdown();
        }
    }
}
