package com.crypto.api.service;

import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.config.ModelProperties;
import com.crypto.api.entity.ModelShadowComparisonEntity;
import com.crypto.api.entity.ModelTrainingRunEntity;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.repository.ModelShadowComparisonMapper;
import com.crypto.api.repository.ModelTrainingRunMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelTrainingGovernanceServiceTest {

    @Test
    void externalTrainingAndShadowOrchestrationMustNotHoldTransactions() throws Exception {
        Method training = ModelTrainingGovernanceService.class.getMethod("startTraining",
                ModelTrainingGovernanceService.TrainingRequest.class, String.class);
        Method shadow = ModelTrainingGovernanceService.class.getMethod("executeReadOnlyShadowComparison",
                ModelTrainingGovernanceService.ShadowExecutionRequest.class, String.class);

        assertNull(training.getAnnotation(Transactional.class));
        assertNull(shadow.getAnnotation(Transactional.class));
    }

    @Test
    void shouldFailClosedForSyntheticOrBootstrapRequestsBeforeStartingProcess() {
        ModelProperties properties = enabledProperties();
        ControlledModelTrainingExecutor executor = mock(ControlledModelTrainingExecutor.class);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties, executor,
                mock(ModelVersionRegistry.class), runMapper, successfulShadowMapper());

        assertThrows(BusinessException.class, () -> service.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.synthetic", "1m",
                        List.of("BTC-USDT"), 1, 15, 5_000),
                "ops", Path.of("/tmp")));

        verify(executor, never()).execute(any(), any(), any(), anyLong(), any());
        verify(runMapper, never()).insertLeasedRunning(any(), anyLong(), anyLong());
    }

    @Test
    void trainingContractRejectsUnversionedTimeframeAndHorizon() {
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(enabledProperties(),
                mock(ControlledModelTrainingExecutor.class), mock(ModelVersionRegistry.class),
                successfulRunMapper(), successfulShadowMapper());

        assertThrows(BusinessException.class, () -> service.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("signal-model", "candidate-1", "5m",
                        List.of("BTC-USDT"), 30, 30, 5_000),
                "ops", Path.of("/tmp")));
        assertThrows(BusinessException.class, () -> service.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("signal-model", "candidate-1", "1m",
                        List.of("BTC-USDT"), 30, 15, 5_000),
                "ops", Path.of("/tmp")));
    }

    @Test
    void invalidLeaseOrLifecycleConfigurationMustFailBeforeDatabaseAdmission() {
        ModelProperties properties = enabledProperties();
        properties.getTraining().setLeaseDurationMs(1_000L);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties,
                mock(ControlledModelTrainingExecutor.class), mock(ModelVersionRegistry.class), runMapper,
                successfulShadowMapper());
        ModelTrainingGovernanceService.TrainingRequest request =
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-1", "1m",
                        List.of("BTC-USDT"), 30, 30, 5_000);

        assertThrows(IllegalStateException.class,
                () -> service.startTrainingAtRepositoryRoot(request, "ops", Path.of("/tmp")));
        verify(runMapper, never()).insertLeasedRunning(any(), anyLong(), anyLong());

        properties.getTraining().setLeaseDurationMs(120_000L);
        properties.getTraining().setTimeoutMs(1_000L);
        assertThrows(IllegalStateException.class,
                () -> service.startTrainingAtRepositoryRoot(request, "ops", Path.of("/tmp")));
        verify(runMapper, never()).insertLeasedRunning(any(), anyLong(), anyLong());
    }

    @Test
    void concurrentTrainingShouldBeRejectedByDatabaseLeaseAndPermitRetryAfterCompletion() throws Exception {
        ModelProperties properties = enabledProperties();
        ControlledModelTrainingExecutor executor = mock(ControlledModelTrainingExecutor.class);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        Path root = Files.createTempDirectory("controlled-training-root");
        Files.createDirectories(root.resolve("tools/model"));
        Files.writeString(root.resolve("tools/model/train_signal_model.py"), "# controlled test entry point\n");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(executor.execute(any(), any(), any(), anyLong(), any())).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("test training release timed out");
            }
            return new ControlledModelTrainingExecutor.ExecutionResult(false, 1, false, "expected test failure");
        });
        when(runMapper.insertLeasedRunning(any(), anyLong(), anyLong()))
                .thenReturn(1)
                .thenThrow(new DuplicateKeyException("running slot occupied"))
                .thenReturn(1);
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties, executor,
                mock(ModelVersionRegistry.class), runMapper, successfulShadowMapper());
        ModelTrainingGovernanceService.TrainingRequest request =
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-1", "1m",
                        List.of("BTC-USDT"), 30, 30, 5_000);
        AtomicReference<ModelTrainingGovernanceService.TrainingRunSnapshot> first = new AtomicReference<>();
        Thread worker = Thread.ofPlatform().start(() -> first.set(
                service.startTrainingAtRepositoryRoot(request, "ops", root)));
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        BusinessException conflict = assertThrows(BusinessException.class,
                () -> service.startTrainingAtRepositoryRoot(request, "ops", root));
        assertEquals(BizCode.RESOURCE_CONFLICT.getCode(), conflict.getBizCode());

        release.countDown();
        worker.join(5_000);
        assertEquals("FAILED", first.get().status());

        ModelTrainingGovernanceService.TrainingRunSnapshot retry =
                service.startTrainingAtRepositoryRoot(request, "ops", root);
        assertEquals("FAILED", retry.status());
    }

    @Test
    void admissionTimingConfirmationFailureMustPreventProcessStart() throws Exception {
        ModelProperties properties = enabledProperties();
        ControlledModelTrainingExecutor executor = mock(ControlledModelTrainingExecutor.class);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        when(runMapper.selectOwnedTiming(any(), any())).thenReturn(null);
        Path root = Files.createTempDirectory("controlled-training-root");
        Files.createDirectories(root.resolve("tools/model"));
        Files.writeString(root.resolve("tools/model/train_signal_model.py"), "# controlled test entry point\n");
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties, executor,
                mock(ModelVersionRegistry.class), runMapper, successfulShadowMapper());

        assertThrows(ModelTrainingGovernanceService.TrainingLeaseLostException.class,
                () -> service.startTrainingAtRepositoryRoot(
                        new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-1", "1m",
                                List.of("BTC-USDT"), 30, 30, 5_000),
                        "ops", root));
        verify(executor, never()).execute(any(), any(), any(), anyLong(), any());
    }

    @Test
    void lifecycleLeaseTreatsZeroRowRenewalAsAuthoritativeLoss() {
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        when(runMapper.renewLease(any(), any(), anyLong())).thenReturn(0);
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(enabledProperties(),
                mock(ControlledModelTrainingExecutor.class), mock(ModelVersionRegistry.class), runMapper,
                successfulShadowMapper());
        long now = System.nanoTime();

        try (var lease = service.new TrainingLifecycleLease(
                "train-zero", "lease-zero", 30_000L,
                now + TimeUnit.SECONDS.toNanos(30), now + TimeUnit.MINUTES.toNanos(1))) {
            assertThrows(ModelTrainingGovernanceService.TrainingLeaseLostException.class,
                    lease::assertOwned);
        }
    }

    @Test
    void lifecycleLeaseSurfacesRenewalExceptionAfterConfirmedLocalExpiry() throws Exception {
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        when(runMapper.renewLease(any(), any(), anyLong()))
                .thenThrow(new IllegalStateException("database unavailable"));
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(enabledProperties(),
                mock(ControlledModelTrainingExecutor.class), mock(ModelVersionRegistry.class), runMapper,
                successfulShadowMapper());
        long now = System.nanoTime();

        try (var lease = service.new TrainingLifecycleLease(
                "train-error", "lease-error", 30_000L,
                now + TimeUnit.MILLISECONDS.toNanos(5), now + TimeUnit.MINUTES.toNanos(1))) {
            lease.assertOwned();
            Thread.sleep(10L);
            var failure = assertThrows(
                    ModelTrainingGovernanceService.TrainingRenewalInconclusiveException.class,
                    lease::assertUsable);
            assertTrue(failure.getCause() instanceof IllegalStateException);
        }
    }

    @Test
    void lifecycleLeaseStopsRenewalAfterClose() {
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(enabledProperties(),
                mock(ControlledModelTrainingExecutor.class), mock(ModelVersionRegistry.class), runMapper,
                successfulShadowMapper());
        long now = System.nanoTime();
        var lease = service.new TrainingLifecycleLease(
                "train-close", "lease-close", 30_000L,
                now + TimeUnit.SECONDS.toNanos(30), now + TimeUnit.MINUTES.toNanos(1));

        lease.close();
        lease.renew();

        assertTrue(lease.isClosed());
        verify(runMapper, never()).renewLease(any(), any(), anyLong());
    }

    @Test
    void recentRunsMustReconcileExpiredLeasesBeforeReading() {
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        when(runMapper.selectList(any())).thenReturn(List.of());
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(enabledProperties(),
                mock(ControlledModelTrainingExecutor.class), mock(ModelVersionRegistry.class), runMapper,
                successfulShadowMapper());

        assertTrue(service.recentTrainingRuns(20).isEmpty());

        verify(runMapper).failExpiredRunning();
        verify(runMapper).selectList(any());
    }

    @Test
    void shouldRegisterOnlyCandidateAfterValidatedRealDatasetManifest() throws Exception {
        ModelProperties properties = enabledProperties();
        ControlledModelTrainingExecutor executor = mock(ControlledModelTrainingExecutor.class);
        ModelVersionRegistry registry = mock(ModelVersionRegistry.class);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        Path root = Files.createTempDirectory("controlled-training-root");
        Files.createDirectories(root.resolve("tools/model"));
        Files.writeString(root.resolve("tools/model/train_signal_model.py"), "# controlled test entry point\n");
        when(executor.execute(any(), any(), any(), anyLong(), any())).thenAnswer(invocation -> {
            Path requestedOutput = invocation.getArgument(1);
            Files.createDirectories(requestedOutput);
            Path requestedArtifact = requestedOutput.resolve("signal_model.json");
            writeValidModel(requestedArtifact, "dl-v1.real-1");
            Files.writeString(requestedOutput.resolve("model_registry_manifest.json"), """
                    {
                      "modelName":"dl-v1",
                      "modelVersion":"dl-v1.real-1",
                      "featureVersion":"technical-1m-v1",
                      "trainingWindow":"2026-07-01..2026-07-31",
                      "trainingDataset":"clickhouse://crypto_data/ads_feature_snapshot_1m+dws_kline_1m",
                      "status":"TRAINED",
                      "artifacts":{"model":"%s","modelSha256":"%s"},
                      "metrics":{"accuracy":0.72},
                      "dataset":{"source":"clickhouse","sampleCount":5000}
                    }
                    """.formatted(jsonPath(requestedArtifact), sha256(requestedArtifact)));
            return new ControlledModelTrainingExecutor.ExecutionResult(true, 0, false, "ok");
        });
        when(registry.registerControlledCandidate(any(), any())).thenReturn(null);
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties, executor, registry,
                runMapper, successfulShadowMapper());

        ModelTrainingGovernanceService.TrainingRunSnapshot snapshot = service.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-1", "1m",
                        List.of("BTC-USDT"), 30, 30, 5_000),
                "ops", root);

        assertEquals("REGISTERED_CANDIDATE", snapshot.status(), snapshot.failureReason());
        var registration = org.mockito.ArgumentCaptor.forClass(ModelVersionRegistry.ModelRegistryRegistration.class);
        verify(registry).registerControlledCandidate(registration.capture(), any());
        assertEquals("CANDIDATE", registration.getValue().status());
    }

    @Test
    void shouldResolveRelativeArtifactPathInsideControlledOutputDirectoryAndRejectTraversal() throws Exception {
        ModelProperties properties = enabledProperties();
        properties.setFeatureProcessingDelayMs(90_000L);
        ControlledModelTrainingExecutor executor = mock(ControlledModelTrainingExecutor.class);
        ModelVersionRegistry registry = mock(ModelVersionRegistry.class);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        Path root = Files.createTempDirectory("controlled-training-root");
        Files.createDirectories(root.resolve("tools/model"));
        Files.writeString(root.resolve("tools/model/train_signal_model.py"), "# controlled test entry point\n");
        when(executor.execute(any(), any(), any(), anyLong(), any())).thenAnswer(invocation -> {
            List<String> arguments = invocation.getArgument(2);
            assertTrue(arguments.contains("--feature-processing-delay-ms"));
            assertEquals("90000", arguments.get(arguments.indexOf("--feature-processing-delay-ms") + 1));
            Path requestedOutput = invocation.getArgument(1);
            Files.createDirectories(requestedOutput);
            Path requestedArtifact = requestedOutput.resolve("linear_signal_model_v1.json");
            writeValidModel(requestedArtifact, "dl-v1.real-1");
            Files.writeString(requestedOutput.resolve("model_registry_manifest.json"), """
                    {
                      "modelName":"dl-v1",
                      "modelVersion":"dl-v1.real-1",
                      "featureVersion":"technical-1m-v1",
                      "trainingWindow":"2026-07-01..2026-07-31",
                      "trainingDataset":"clickhouse://crypto_data/ads_feature_snapshot_1m+dws_kline_1m",
                      "status":"TRAINED",
                      "artifacts":{"model":"linear_signal_model_v1.json","modelSha256":"%s"},
                      "metrics":{"accuracy":0.72},
                      "dataset":{"source":"clickhouse","sampleCount":5000}
                    }
                    """.formatted(sha256(requestedArtifact)));
            return new ControlledModelTrainingExecutor.ExecutionResult(true, 0, false, "ok");
        });
        when(registry.registerControlledCandidate(any(), any())).thenReturn(null);
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties, executor, registry,
                runMapper, successfulShadowMapper());

        ModelTrainingGovernanceService.TrainingRunSnapshot snapshot = service.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-1", "1m",
                        List.of("BTC-USDT"), 30, 30, 5_000),
                "ops", root);

        assertEquals("REGISTERED_CANDIDATE", snapshot.status(), snapshot.failureReason());

        ControlledModelTrainingExecutor traversalExecutor = mock(ControlledModelTrainingExecutor.class);
        when(traversalExecutor.execute(any(), any(), any(), anyLong(), any())).thenAnswer(invocation -> {
            Path requestedOutput = invocation.getArgument(1);
            Files.createDirectories(requestedOutput);
            Path escapedArtifact = requestedOutput.getParent().resolve("escaped_model.json");
            writeValidModel(escapedArtifact, "dl-v1.real-2");
            Files.writeString(requestedOutput.resolve("model_registry_manifest.json"), """
                    {
                      "modelName":"dl-v1",
                      "modelVersion":"dl-v1.real-2",
                      "featureVersion":"technical-1m-v1",
                      "trainingWindow":"2026-07-01..2026-07-31",
                      "trainingDataset":"clickhouse://crypto_data/ads_feature_snapshot_1m+dws_kline_1m",
                      "status":"TRAINED",
                      "artifacts":{"model":"../escaped_model.json","modelSha256":"%s"},
                      "metrics":{"accuracy":0.72},
                      "dataset":{"source":"clickhouse","sampleCount":5000}
                    }
                    """.formatted(sha256(escapedArtifact)));
            return new ControlledModelTrainingExecutor.ExecutionResult(true, 0, false, "ok");
        });
        ModelTrainingGovernanceService traversalService = new ModelTrainingGovernanceService(properties,
                traversalExecutor, registry, runMapper, successfulShadowMapper());

        ModelTrainingGovernanceService.TrainingRunSnapshot traversalSnapshot = traversalService.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-2", "1m",
                        List.of("BTC-USDT"), 30, 30, 5_000),
                "ops", root);
        assertEquals("FAILED", traversalSnapshot.status());
        assertEquals("TRAINING_ARTIFACT_INVALID", traversalSnapshot.failureCode());
    }

    @Test
    void registrationFailureClosesRunAndDeletesCandidateArtifacts() throws Exception {
        ModelProperties properties = enabledProperties();
        ControlledModelTrainingExecutor executor = mock(ControlledModelTrainingExecutor.class);
        ModelVersionRegistry registry = mock(ModelVersionRegistry.class);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        Path root = Files.createTempDirectory("controlled-training-root");
        Files.createDirectories(root.resolve("tools/model"));
        Files.writeString(root.resolve("tools/model/train_signal_model.py"), "# controlled test entry point\n");
        AtomicReference<Path> outputRef = new AtomicReference<>();
        when(executor.execute(any(), any(), any(), anyLong(), any())).thenAnswer(invocation -> {
            Path output = invocation.getArgument(1);
            outputRef.set(output);
            Files.createDirectories(output);
            Path artifact = output.resolve("signal_model.json");
            writeValidModel(artifact, "dl-v1.real-1");
            Files.writeString(output.resolve("model_registry_manifest.json"), """
                    {"modelName":"dl-v1","modelVersion":"dl-v1.real-1","featureVersion":"technical-1m-v1",
                     "trainingWindow":"2026-07-01..2026-07-31",
                     "trainingDataset":"clickhouse://crypto_data/ads_feature_snapshot_1m",
                     "status":"TRAINED","artifacts":{"model":"%s","modelSha256":"%s"},
                     "metrics":{"accuracy":0.72},"dataset":{"source":"clickhouse","sampleCount":5000}}
                    """.formatted(jsonPath(artifact), sha256(artifact)));
            return new ControlledModelTrainingExecutor.ExecutionResult(true, 0, false, "ok");
        });
        when(registry.registerControlledCandidate(any(), any()))
                .thenThrow(new IllegalStateException("registry unavailable"));
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties, executor, registry,
                runMapper, successfulShadowMapper());

        ModelTrainingGovernanceService.TrainingRunSnapshot snapshot = service.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-1", "1m",
                        List.of("BTC-USDT"), 30, 30, 5_000),
                "ops", root);

        assertEquals("FAILED", snapshot.status());
        assertEquals("TRAINING_REGISTRATION_FAILED", snapshot.failureCode());
        assertTrue(Files.notExists(outputRef.get()));
        verify(runMapper).failOwned(any(), any(),
                org.mockito.ArgumentMatchers.eq("TRAINING_REGISTRATION_FAILED"), any());
    }

    @Test
    void shouldRejectSyntheticManifestWithoutCreatingCandidate() throws Exception {
        ModelProperties properties = enabledProperties();
        ControlledModelTrainingExecutor executor = mock(ControlledModelTrainingExecutor.class);
        ModelVersionRegistry registry = mock(ModelVersionRegistry.class);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        Path root = Files.createTempDirectory("controlled-training-root");
        Files.createDirectories(root.resolve("tools/model"));
        Files.writeString(root.resolve("tools/model/train_signal_model.py"), "# controlled test entry point\n");
        when(executor.execute(any(), any(), any(), anyLong(), any())).thenAnswer(invocation -> {
            Path output = invocation.getArgument(1);
            Files.createDirectories(output);
            Path artifact = output.resolve("signal_model.json");
            writeValidModel(artifact, "dl-v1.real-1");
            Files.writeString(output.resolve("model_registry_manifest.json"), """
                    {"modelName":"dl-v1","modelVersion":"dl-v1.real-1","featureVersion":"technical-1m-v1",
                     "trainingWindow":"synthetic-samples-5000","trainingDataset":"synthetic://signal-model/bootstrap",
                     "status":"TRAINED","artifacts":{"model":"%s","modelSha256":"%s"},
                     "metrics":{"accuracy":0.72},"dataset":{"source":"synthetic","sampleCount":5000}}
                    """.formatted(jsonPath(artifact), sha256(artifact)));
            return new ControlledModelTrainingExecutor.ExecutionResult(true, 0, false, "ok");
        });
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties, executor, registry,
                runMapper, successfulShadowMapper());

        ModelTrainingGovernanceService.TrainingRunSnapshot snapshot = service.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-1", "1m",
                        List.of("BTC-USDT"), 30, 30, 5_000), "ops", root);

        assertEquals("FAILED", snapshot.status());
        assertEquals("TRAINING_ARTIFACT_INVALID", snapshot.failureCode());
        verify(registry, never()).registerModelArtifact(any());
    }

    @Test
    void shouldFailClosedForMismatchedArtifactHashOrScorecard() throws Exception {
        ModelProperties properties = enabledProperties();
        ControlledModelTrainingExecutor executor = mock(ControlledModelTrainingExecutor.class);
        ModelVersionRegistry registry = mock(ModelVersionRegistry.class);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        Path root = Files.createTempDirectory("controlled-training-root");
        Files.createDirectories(root.resolve("tools/model"));
        Files.writeString(root.resolve("tools/model/train_signal_model.py"), "# controlled test entry point\n");
        when(executor.execute(any(), any(), any(), anyLong(), any())).thenAnswer(invocation -> {
            Path output = invocation.getArgument(1);
            Files.createDirectories(output);
            Path artifact = output.resolve("signal_model.json");
            writeValidModel(artifact, "dl-v1.real-1");
            Files.writeString(output.resolve("model_registry_manifest.json"), """
                    {"modelName":"dl-v1","modelVersion":"dl-v1.real-1","featureVersion":"technical-1m-v1",
                     "trainingWindow":"2026-07-01..2026-07-31","trainingDataset":"clickhouse://crypto_data/ads_feature_snapshot_1m",
                     "status":"TRAINED","artifacts":{"model":"%s","modelSha256":"mismatch"},
                     "metrics":{"accuracy":0.72},"dataset":{"source":"clickhouse","sampleCount":5000}}
                    """.formatted(jsonPath(artifact)));
            return new ControlledModelTrainingExecutor.ExecutionResult(true, 0, false, "ok");
        });
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties, executor, registry,
                runMapper, successfulShadowMapper());

        ModelTrainingGovernanceService.TrainingRunSnapshot snapshot = service.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-1", "1m",
                        List.of("BTC-USDT"), 30, 30, 5_000), "ops", root);

        assertEquals("FAILED", snapshot.status());
        assertEquals("TRAINING_ARTIFACT_INVALID", snapshot.failureCode());
        verify(registry, never()).registerModelArtifact(any());
    }

    @Test
    void shouldPersistClassifiedProcessFailuresWithoutRegisteringCandidate() {
        ModelProperties properties = enabledProperties();
        ControlledModelTrainingExecutor executor = mock(ControlledModelTrainingExecutor.class);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        Path root;
        try {
            root = Files.createTempDirectory("controlled-training-root");
            Files.createDirectories(root.resolve("tools/model"));
            Files.writeString(root.resolve("tools/model/train_signal_model.py"), "# controlled test entry point\n");
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        when(executor.execute(any(), any(), any(), anyLong(), any())).thenReturn(
                new ControlledModelTrainingExecutor.ExecutionResult(false, -1, true, "timed out"));
        ModelVersionRegistry registry = mock(ModelVersionRegistry.class);
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties, executor, registry,
                runMapper, successfulShadowMapper());

        ModelTrainingGovernanceService.TrainingRunSnapshot snapshot = service.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-1", "1m",
                        List.of("BTC-USDT"), 30, 30, 5_000), "ops", root);

        assertEquals("FAILED", snapshot.status());
        assertEquals("TRAINING_TIMEOUT", snapshot.failureCode());
        verify(runMapper).failOwned(any(), any(), any(), any());
        verify(registry, never()).registerModelArtifact(any());
    }

    @Test
    void executorStartupFailureMustPersistTerminalFailedRun() throws Exception {
        ModelProperties properties = enabledProperties();
        ControlledModelTrainingExecutor executor = mock(ControlledModelTrainingExecutor.class);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        Path root = Files.createTempDirectory("controlled-training-root");
        Files.createDirectories(root.resolve("tools/model"));
        Files.writeString(root.resolve("tools/model/train_signal_model.py"), "# controlled test entry point\n");
        when(executor.execute(any(), any(), any(), anyLong(), any())).thenThrow(new IllegalStateException("could not start"));
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties, executor,
                mock(ModelVersionRegistry.class), runMapper, successfulShadowMapper());

        ModelTrainingGovernanceService.TrainingRunSnapshot snapshot = service.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-1", "1m",
                        List.of("BTC-USDT"), 30, 30, 5_000), "ops", root);

        assertEquals("FAILED", snapshot.status());
        assertEquals("TRAINING_EXECUTION_FAILED", snapshot.failureCode());
        verify(runMapper).failOwned(any(), any(), any(), any());
    }

    @Test
    void failureReasonUsesPublicMessageForNewAndExistingRuns() throws Exception {
        ModelProperties properties = enabledProperties();
        ControlledModelTrainingExecutor executor = mock(ControlledModelTrainingExecutor.class);
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        Path root = Files.createTempDirectory("controlled-training-root");
        Files.createDirectories(root.resolve("tools/model"));
        Files.writeString(root.resolve("tools/model/train_signal_model.py"), "# controlled test entry point\n");
        when(executor.execute(any(), any(), any(), anyLong(), any())).thenThrow(new IllegalStateException("internal model path"));
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties, executor,
                mock(ModelVersionRegistry.class), runMapper, successfulShadowMapper());

        ModelTrainingGovernanceService.TrainingRunSnapshot snapshot = service.startTrainingAtRepositoryRoot(
                new ModelTrainingGovernanceService.TrainingRequest("dl-v1", "dl-v1.real-1", "1m",
                        List.of("BTC-USDT"), 30, 30, 5_000), "ops", root);

        assertEquals("训练进程执行失败", snapshot.failureReason());
        var reason = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(runMapper).failOwned(any(), any(), any(), reason.capture());
        assertEquals(snapshot.failureReason(), reason.getValue());

        when(runMapper.selectList(any())).thenReturn(List.of(ModelTrainingRunEntity.builder()
                .status("FAILED").failureCode("TRAINING_EXECUTION_FAILED")
                .failureReason("legacy process output with internal model path").build()));
        assertEquals(snapshot.failureReason(), service.recentTrainingRuns(1).getFirst().failureReason());
    }

    @Test
    void successfulShadowExecutionWritesOnlyImmutableComparisonAudit() throws Exception {
        ModelProperties properties = enabledProperties();
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        ModelShadowComparisonMapper shadowMapper = successfulShadowMapper();
        ModelVersionRegistry registry = mock(ModelVersionRegistry.class);
        FeatureModelRepository featureRepository = mock(FeatureModelRepository.class);
        ReadOnlyShadowComparisonExecutor shadowExecutor = mock(ReadOnlyShadowComparisonExecutor.class);
        Path root = Files.createTempDirectory("controlled-training-root");
        Files.createDirectories(root.resolve("tools/model"));
        Files.writeString(root.resolve("tools/model/train_signal_model.py"), "# controlled test entry point\n");
        Path artifact = root.resolve("var/model-training/train-1/signal_model.json");
        Files.createDirectories(artifact.getParent());
        writeValidModel(artifact, "dl-v1.real-1");
        ModelTrainingRunEntity run = ModelTrainingRunEntity.builder()
                .runId("train-1").status("REGISTERED_CANDIDATE")
                .modelName("dl-v1").modelVersion("dl-v1.real-1")
                .artifactUri(artifact.toString()).artifactSha256(sha256(artifact))
                .featureVersion("technical-1m-v1").build();
        when(runMapper.selectOne(any())).thenReturn(run);
        when(shadowExecutor.baselineIdentity()).thenReturn(new ReadOnlyShadowComparisonExecutor.BaselineIdentity(
                "rule-baseline", "rule-baseline-2026-08", "rules://deterministic-signal-score",
                properties.getBaselineArtifactSha256(), SignalFeaturePreprocessor.SCHEMA_VERSION,
                "deterministic-rule-score", true));
        when(shadowExecutor.loadFeatureSnapshots(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of(java.util.Map.of("rsi", 50.0d)));
        when(shadowExecutor.compare(anyString(), anyString(), anyString(), anyString(), any())).thenReturn(
                new ReadOnlyShadowComparisonExecutor.ShadowMetrics(1, 0.25d, 0.0d, 1, 0));
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(properties,
                mock(ControlledModelTrainingExecutor.class), registry, runMapper, shadowMapper, featureRepository,
                shadowExecutor);

        ModelTrainingGovernanceService.ShadowComparisonSnapshot snapshot =
                service.executeReadOnlyShadowComparisonAtRepositoryRoot(
                        new ModelTrainingGovernanceService.ShadowExecutionRequest("train-1", "rule-baseline",
                                "rule-baseline-2026-08", List.of("BTC-USDT"), "1m",
                                java.time.LocalDateTime.parse("2026-08-01T00:00:00"),
                                java.time.LocalDateTime.parse("2026-08-01T01:00:00"), 10),
                        "ops", root);

        assertEquals(1, snapshot.coverageCount());
        assertEquals(0.25d, snapshot.differenceRate());
        var comparison = org.mockito.ArgumentCaptor.forClass(ModelShadowComparisonEntity.class);
        verify(shadowMapper).insert(comparison.capture());
        assertEquals("READ_ONLY_EXECUTED", new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(comparison.getValue().getDetailsJson()).get("mode").asText());
        assertEquals("rule-baseline", new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(comparison.getValue().getDetailsJson()).get("actualBaselineModelName").asText());
        assertEquals(properties.getBaselineArtifactSha256(), new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(comparison.getValue().getDetailsJson()).get("actualBaselineArtifactSha256").asText());
        verify(registry, never()).registerModelArtifact(any());
    }

    @Test
    void shadowExecutionMustNotProceedWithoutValidatedCandidateRun() {
        ModelTrainingRunMapper runMapper = successfulRunMapper();
        when(runMapper.selectOne(any())).thenReturn(ModelTrainingRunEntity.builder().status("FAILED").build());
        ModelTrainingGovernanceService service = new ModelTrainingGovernanceService(enabledProperties(),
                mock(ControlledModelTrainingExecutor.class), mock(ModelVersionRegistry.class), runMapper,
                successfulShadowMapper(), mock(com.crypto.api.repository.FeatureModelRepository.class),
                mock(ReadOnlyShadowComparisonExecutor.class));

        BusinessException conflict = assertThrows(BusinessException.class, () -> service.executeReadOnlyShadowComparison(
                new ModelTrainingGovernanceService.ShadowExecutionRequest("train-1", "stat-v1", "v1",
                        List.of("BTC-USDT"), "1m", java.time.LocalDateTime.parse("2026-08-01T00:00:00"),
                        java.time.LocalDateTime.parse("2026-08-01T01:00:00"), 10),
                "ops"));
        assertEquals(BizCode.RESOURCE_CONFLICT.getCode(), conflict.getBizCode());
    }

    private ModelTrainingRunMapper successfulRunMapper() {
        ModelTrainingRunMapper mapper = mock(ModelTrainingRunMapper.class);
        when(mapper.insertLeasedRunning(any(), anyLong(), anyLong())).thenReturn(1);
        when(mapper.selectOwnedTiming(any(), any())).thenReturn(leaseTiming(120_000_000L, 300_000_000L));
        when(mapper.renewLease(any(), any(), anyLong())).thenReturn(1);
        when(mapper.completeOwnedCandidate(any())).thenReturn(1);
        when(mapper.failOwned(any(), any(), any(), any())).thenReturn(1);
        return mapper;
    }

    private ModelTrainingRunMapper.TrainingLeaseTiming leaseTiming(
            long leaseRemainingMicros, long lifecycleRemainingMicros) {
        ModelTrainingRunMapper.TrainingLeaseTiming timing = new ModelTrainingRunMapper.TrainingLeaseTiming();
        timing.setLeaseRemainingMicros(leaseRemainingMicros);
        timing.setLifecycleRemainingMicros(lifecycleRemainingMicros);
        return timing;
    }

    private ModelShadowComparisonMapper successfulShadowMapper() {
        ModelShadowComparisonMapper mapper = mock(ModelShadowComparisonMapper.class);
        when(mapper.insert((ModelShadowComparisonEntity) any())).thenReturn(1);
        return mapper;
    }

    private ModelProperties enabledProperties() {
        ModelProperties properties = new ModelProperties();
        properties.getTraining().setEnabled(true);
        properties.getTraining().setArtifactRoot("var/model-training");
        properties.getTraining().setMinSamples(5_000);
        properties.getTraining().setMaxSamples(50_000);
        properties.getTraining().setMinLookbackDays(7);
        properties.getTraining().setMaxLookbackDays(180);
        return properties;
    }

    private String sha256(Path path) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    private String jsonPath(Path path) {
        return path.toString().replace("\\", "\\\\");
    }

    private void writeValidModel(Path path, String version) throws Exception {
        Files.writeString(path, """
                {
                  "version":"%s",
                  "modelFamily":"logistic_regression",
                  "positiveLabel":"UP",
                  "negativeLabel":"DOWN",
                  "featurePreprocessingVersion":"signal-feature-preprocess",
                  "featureSpecDigest":"%s",
                  "featureNames":["normalizedRsi","normalizedMacdRatio","normalizedRealizedVolatility","trendBias"],
                  "linearWeights":{"normalizedRsi":0.1,"normalizedMacdRatio":0.2,"normalizedRealizedVolatility":-0.3,"trendBias":0.4},
                  "bias":0.0
                }
                """.formatted(version, SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST));
    }
}
