package com.crypto.api.service;

import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

class ModelPredictionClientTest {

    private static final String DIGEST = "a".repeat(64);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void acceptsOnlyACompletePythonModelIdentityAndScoreContract() throws Exception {
        CognitionSidecarGateway gateway = mock(CognitionSidecarGateway.class);
        when(gateway.isEnabled()).thenReturn(true);
        when(gateway.post(eq("/internal/models/predict"), any())).thenReturn(JSON.readTree("""
                {
                  "requestId":"request-1",
                  "results":[{
                    "snapshotId":"snapshot-1",
                    "snapshotDigest":"snapshot-digest",
                    "requestedArtifactDigest":"%s",
                    "actualArtifactDigest":"%s",
                    "status":"OK",
                    "modelFamily":"logistic_regression",
                    "engine":"python_linear",
                    "featureSpecDigest":"%s",
                    "scoreRaw":"0.7000000000",
                    "decisionScore":"0.700000",
                    "scoreSemantics":"uncalibrated_direction_score",
                    "generatedAt":"%s"
                  }]
                }
                """.formatted(DIGEST, DIGEST, SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST, Instant.now())));

        ModelPredictionClient client = new ModelPredictionClient(gateway);
        Optional<ModelPredictionClient.Prediction> prediction = client.predict(
                "request-1", DIGEST, snapshot());

        assertTrue(prediction.isPresent());
        assertTrue(prediction.get().decisionScore().toPlainString().startsWith("0.7"));
    }

    @Test
    void rejectsAResponseThatOmitsModelIdentityEvenWhenScoreIsPresent() throws Exception {
        CognitionSidecarGateway gateway = mock(CognitionSidecarGateway.class);
        when(gateway.isEnabled()).thenReturn(true);
        when(gateway.post(eq("/internal/models/predict"), any())).thenReturn(JSON.readTree("""
                {"requestId":"request-1","results":[{
                  "snapshotId":"snapshot-1","snapshotDigest":"snapshot-digest",
                  "requestedArtifactDigest":"%s","actualArtifactDigest":"%s",
                  "status":"OK","featureSpecDigest":"%s",
                  "scoreRaw":"0.7000000000","decisionScore":"0.700000",
                  "generatedAt":"%s"
                }]}
                """.formatted(DIGEST, DIGEST, SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST, Instant.now())));

        assertTrue(new ModelPredictionClient(gateway).predict("request-1", DIGEST, snapshot()).isEmpty());
    }

    @Test
    void rejectsAResponseWhoseDecisionScoreDoesNotRoundFromRawScore() throws Exception {
        CognitionSidecarGateway gateway = mock(CognitionSidecarGateway.class);
        when(gateway.isEnabled()).thenReturn(true);
        when(gateway.post(eq("/internal/models/predict"), any())).thenReturn(JSON.readTree("""
                {"requestId":"request-1","results":[{
                  "snapshotId":"snapshot-1","snapshotDigest":"snapshot-digest",
                  "requestedArtifactDigest":"%s","actualArtifactDigest":"%s",
                  "status":"OK","modelFamily":"logistic_regression","engine":"python_linear",
                  "featureSpecDigest":"%s","scoreRaw":"0.700001",
                  "decisionScore":"0.700000","scoreSemantics":"uncalibrated_direction_score",
                  "generatedAt":"%s"
                }]}
                """.formatted(DIGEST, DIGEST, SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST, Instant.now())));

        assertTrue(new ModelPredictionClient(gateway).predict("request-1", DIGEST, snapshot()).isEmpty());
    }

    @Test
    void rejectsUnknownArtifactPointerAndNonCanonicalWindowBeforeCallingSidecar() {
        CognitionSidecarGateway gateway = mock(CognitionSidecarGateway.class);
        when(gateway.isEnabled()).thenReturn(true);
        ModelPredictionClient client = new ModelPredictionClient(gateway);

        assertTrue(client.predict("request-1", "0".repeat(64), snapshot()).isEmpty());
        ModelPredictionClient.Snapshot wrongWindow = new ModelPredictionClient.Snapshot(
                "snapshot-1", "snapshot-digest", "BTC-USDT", "1m",
                LocalDateTime.of(2026, 8, 28, 11, 58), LocalDateTime.of(2026, 8, 28, 12, 0),
                LocalDateTime.of(2026, 8, 28, 12, 0, 2), 121, "VALID", 50.0d, 0.0d, 0.02d, 0.0d);
        assertTrue(client.predict("request-1", DIGEST, wrongWindow).isEmpty());
        ModelPredictionClient.Snapshot notAvailable = new ModelPredictionClient.Snapshot(
                "snapshot-1", "snapshot-digest", "BTC-USDT", "1m",
                LocalDateTime.of(2026, 8, 28, 11, 58), LocalDateTime.of(2026, 8, 28, 12, 0),
                LocalDateTime.of(2026, 8, 28, 11, 59, 59), 120, "VALID", 50.0d, 0.0d, 0.02d, 0.0d);
        assertTrue(client.predict("request-1", DIGEST, notAvailable).isEmpty());
        verify(gateway, never()).post(any(), any());
    }

    private ModelPredictionClient.Snapshot snapshot() {
        return new ModelPredictionClient.Snapshot(
                "snapshot-1", "snapshot-digest", "BTC-USDT", "1m",
                LocalDateTime.of(2026, 8, 28, 11, 58),
                LocalDateTime.of(2026, 8, 28, 12, 0),
                LocalDateTime.of(2026, 8, 28, 12, 0, 2),
                120, "VALID", 50.0d, 0.0d, 0.02d, 0.0d);
    }
}
