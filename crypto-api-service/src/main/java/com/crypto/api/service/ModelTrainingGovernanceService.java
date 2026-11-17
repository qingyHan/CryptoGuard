package com.crypto.api.service;

import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.config.ModelProperties;
import com.crypto.api.entity.ModelShadowComparisonEntity;
import com.crypto.api.entity.ModelTrainingRunEntity;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.repository.ModelShadowComparisonMapper;
import com.crypto.api.repository.ModelTrainingRunMapper;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 人工触发的受控训练与只读影子审计服务。
 */
@Slf4j
@Service
public class ModelTrainingGovernanceService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String MODEL_TIMEFRAME = "1m";
    private static final int MODEL_HORIZON_MINUTES = 30;
    private static final long MAX_MANIFEST_BYTES = 1_048_576L;
    // 线性 JSON 工件很小；与 Python 在线加载上限保持一致，避免治理层接受
    // 会拖垮 API 容器内存的大文件。
    private static final long MAX_ARTIFACT_BYTES = 1_048_576L;

    private final ModelProperties properties;
    private final ControlledModelTrainingExecutor executor;
    private final ModelVersionRegistry modelVersionRegistry;
    private final ModelTrainingRunMapper trainingRunMapper;
    private final ModelShadowComparisonMapper shadowComparisonMapper;
    private final FeatureModelRepository featureModelRepository;
    private final ReadOnlyShadowComparisonExecutor shadowExecutor;
    private final ModelTrainingPersistenceService persistenceService;

    @Autowired
    public ModelTrainingGovernanceService(ModelProperties properties,
            ControlledModelTrainingExecutor executor,
            ModelVersionRegistry modelVersionRegistry,
            ObjectProvider<ModelTrainingRunMapper> trainingRunMapper,
            ObjectProvider<ModelShadowComparisonMapper> shadowComparisonMapper,
            ObjectProvider<FeatureModelRepository> featureModelRepository,
            ObjectProvider<ReadOnlyShadowComparisonExecutor> shadowExecutor,
            ObjectProvider<ModelTrainingPersistenceService> persistenceService) {
        this.properties = properties;
        this.executor = executor;
        this.modelVersionRegistry = modelVersionRegistry;
        this.trainingRunMapper = trainingRunMapper == null ? null : trainingRunMapper.getIfAvailable();
        this.shadowComparisonMapper = shadowComparisonMapper == null ? null : shadowComparisonMapper.getIfAvailable();
        this.featureModelRepository = featureModelRepository == null ? null : featureModelRepository.getIfAvailable();
        this.shadowExecutor = shadowExecutor == null ? null : shadowExecutor.getIfAvailable();
        this.persistenceService = persistenceService == null ? null : persistenceService.getIfAvailable();
    }

    ModelTrainingGovernanceService(ModelProperties properties,
            ControlledModelTrainingExecutor executor,
            ModelVersionRegistry modelVersionRegistry,
            ModelTrainingRunMapper trainingRunMapper,
            ModelShadowComparisonMapper shadowComparisonMapper) {
        this.properties = properties;
        this.executor = executor;
        this.modelVersionRegistry = modelVersionRegistry;
        this.trainingRunMapper = trainingRunMapper;
        this.shadowComparisonMapper = shadowComparisonMapper;
        this.featureModelRepository = null;
        this.shadowExecutor = null;
        this.persistenceService = trainingRunMapper == null || shadowComparisonMapper == null ? null
                : new ModelTrainingPersistenceService(trainingRunMapper, shadowComparisonMapper, modelVersionRegistry);
    }

    ModelTrainingGovernanceService(ModelProperties properties,
            ControlledModelTrainingExecutor executor,
            ModelVersionRegistry modelVersionRegistry,
            ModelTrainingRunMapper trainingRunMapper,
            ModelShadowComparisonMapper shadowComparisonMapper,
            FeatureModelRepository featureModelRepository,
            ReadOnlyShadowComparisonExecutor shadowExecutor) {
        this.properties = properties;
        this.executor = executor;
        this.modelVersionRegistry = modelVersionRegistry;
        this.trainingRunMapper = trainingRunMapper;
        this.shadowComparisonMapper = shadowComparisonMapper;
        this.featureModelRepository = featureModelRepository;
        this.shadowExecutor = shadowExecutor;
        this.persistenceService = trainingRunMapper == null || shadowComparisonMapper == null ? null
                : new ModelTrainingPersistenceService(trainingRunMapper, shadowComparisonMapper, modelVersionRegistry);
    }

    public TrainingRunSnapshot startTraining(TrainingRequest request, String operator) {
        return startTrainingAtRepositoryRoot(request, operator, resolveRepositoryRoot());
    }

    TrainingRunSnapshot startTrainingAtRepositoryRoot(TrainingRequest request, String operator, Path repositoryRoot) {
        requireAvailable();
        SafeRequest safe = validateRequest(request, operator);
        return executeTrainingAtRepositoryRoot(safe, repositoryRoot);
    }

    private TrainingRunSnapshot executeTrainingAtRepositoryRoot(SafeRequest safe, Path repositoryRoot) {
        String runId = "train-" + UUID.randomUUID().toString().replace("-", "");
        String leaseToken = UUID.randomUUID().toString().replace("-", "");
        long leaseDurationMs = properties.getTraining().getLeaseDurationMs();
        Path outputDirectory = controlledArtifactRoot(repositoryRoot).resolve(runId).normalize();
        ModelTrainingRunEntity run = ModelTrainingRunEntity.builder()
                .runId(runId)
                .operator(safe.operator())
                .status("RUNNING")
                .leaseToken(leaseToken)
                .requestJson(toJson(safe))
                .modelName(safe.modelName())
                .modelVersion(safe.modelVersion())
                .createdAt(DateTimeUtil.nowUtc())
                .updatedAt(DateTimeUtil.nowUtc())
                .build();
        ModelTrainingPersistenceService.TrainingLeaseBudget budget = persistenceService.createRunning(
                run, leaseDurationMs, properties.getTraining().getTimeoutMs());

        try (TrainingLifecycleLease lease = new TrainingLifecycleLease(
                runId, leaseToken, leaseDurationMs,
                budget.leaseExpiryNanos(), budget.lifecycleDeadlineNanos())) {
            ControlledModelTrainingExecutor.ExecutionResult execution;
            try {
                execution = executor.execute(repositoryRoot, outputDirectory,
                        commandArguments(safe, outputDirectory), budget.lifecycleDeadlineNanos(), lease::assertUsable);
            } catch (TrainingLeaseLostException | TrainingRenewalInconclusiveException ex) {
                throw ex;
            } catch (TrainingLifecycleTimeoutException ex) {
                return fail(run, outputDirectory, TrainingFailure.TRAINING_TIMEOUT);
            } catch (RuntimeException ex) {
                log.warn("训练进程执行失败: runId={}, type={}", runId, ex.getClass().getSimpleName());
                return fail(run, outputDirectory, TrainingFailure.TRAINING_EXECUTION_FAILED);
            }
            if (!execution.successful()) {
                log.warn("训练进程未成功结束: runId={}, exitCode={}, timedOut={}",
                        runId, execution.exitCode(), execution.timedOut());
                return fail(run, outputDirectory, execution.timedOut() ? TrainingFailure.TRAINING_TIMEOUT
                        : TrainingFailure.NOT_SCHEDULED);
            }

            lease.assertOwned();
            Manifest manifest = loadAndValidateManifest(
                    outputDirectory, safe, budget.lifecycleDeadlineNanos(), lease::assertUsable);
            lease.assertOwned();
            run.setStatus("REGISTERED_CANDIDATE");
            run.setDatasetSnapshotJson(manifest.datasetJson());
            run.setTrainingDataset(manifest.trainingDataset());
            run.setTrainingWindow(manifest.trainingWindow());
            run.setFeatureVersion(manifest.featureVersion());
            run.setSampleCount(manifest.sampleCount());
            run.setArtifactUri(manifest.artifactUri());
            run.setArtifactSha256(manifest.artifactSha256());
            run.setScorecardJson(manifest.metricsJson());
            run.setCompletedAt(DateTimeUtil.nowUtc());
            run.setUpdatedAt(DateTimeUtil.nowUtc());
            try {
                return toSnapshot(run, persistenceService.completeCandidate(run,
                        new ModelVersionRegistry.ModelRegistryRegistration(
                                "candidate", manifest.modelName(), manifest.modelVersion(), manifest.featureVersion(),
                                manifest.trainingWindow(), manifest.artifactUri(), manifest.artifactSha256(),
                                manifest.trainingDataset(), manifest.metricsJson(), "CANDIDATE", safe.operator(),
                                "validated controlled training run " + runId)));
            } catch (TrainingLeaseLostException | TrainingRenewalInconclusiveException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                log.warn("候选模型注册失败: runId={}, type={}", runId, ex.getClass().getSimpleName());
                return fail(run, outputDirectory, TrainingFailure.TRAINING_REGISTRATION_FAILED);
            }
        } catch (TrainingLeaseLostException | TrainingRenewalInconclusiveException ex) {
            cleanupFailedArtifacts(outputDirectory, runId);
            throw ex;
        } catch (TrainingLifecycleTimeoutException ex) {
            return fail(run, outputDirectory, TrainingFailure.TRAINING_TIMEOUT);
        } catch (RuntimeException ex) {
            log.warn("训练产物校验失败: runId={}, type={}", runId, ex.getClass().getSimpleName());
            return fail(run, outputDirectory, TrainingFailure.TRAINING_ARTIFACT_INVALID);
        }
    }

    public ShadowComparisonSnapshot executeReadOnlyShadowComparison(ShadowExecutionRequest request, String operator) {
        return executeReadOnlyShadowComparisonAtRepositoryRoot(request, operator, resolveRepositoryRoot());
    }

    ShadowComparisonSnapshot executeReadOnlyShadowComparisonAtRepositoryRoot(ShadowExecutionRequest request,
            String operator, Path repositoryRoot) {
        if (shadowComparisonMapper == null || trainingRunMapper == null || persistenceService == null
                || featureModelRepository == null || shadowExecutor == null) {
            throw new BusinessException(BizCode.SERVICE_UNAVAILABLE, "read-only shadow comparison dependencies are unavailable");
        }
        SafeShadowExecutionRequest safe = validateShadowExecutionRequest(request, operator);
        ModelTrainingRunEntity run = trainingRunMapper.selectOne(new QueryWrapper<ModelTrainingRunEntity>()
                .eq("run_id", safe.trainingRunId()).last("LIMIT 1"));
        if (run == null || !"REGISTERED_CANDIDATE".equals(run.getStatus())) {
            throw BusinessException.conflict("shadow comparison requires a validated candidate training run");
        }
        if (blank(run.getArtifactUri()) || blank(run.getArtifactSha256())) {
            throw BusinessException.conflict("candidate training run has no validated artifact identity");
        }
        ReadOnlyShadowComparisonExecutor.BaselineIdentity baselineIdentity = shadowExecutor.baselineIdentity();
        if (!baselineIdentity.verified()) {
            throw new BusinessException(BizCode.SERVICE_UNAVAILABLE, "packaged shadow baseline identity is not verified");
        }
        if (!safe.baselineModelName().equals(baselineIdentity.modelName())
                || !safe.baselineModelVersion().equals(baselineIdentity.modelVersion())) {
            throw BusinessException.badRequest("requested baseline does not match the packaged shadow evaluator");
        }
        List<Map<String, Object>> snapshots = shadowExecutor.loadFeatureSnapshots(featureModelRepository, safe.symbols(),
                safe.start(), safe.end(), safe.timeframe(), safe.snapshotLimit());
        ReadOnlyShadowComparisonExecutor.ShadowMetrics metrics = shadowExecutor.compare(
                "shadow-" + UUID.randomUUID().toString().replace("-", ""),
                run.getArtifactSha256(), safe.baselineModelName(), safe.baselineModelVersion(), snapshots);
        String featureSnapshotRef = "ads_feature_snapshot_1m:" + safe.timeframe() + ":"
                + String.join(",", safe.symbols()) + ":" + safe.start() + ".." + safe.end();
        ModelShadowComparisonEntity entity = ModelShadowComparisonEntity.builder()
                .comparisonId("shadow-" + UUID.randomUUID().toString().replace("-", ""))
                .trainingRunId(run.getRunId())
                .baselineModelName(safe.baselineModelName())
                .baselineModelVersion(safe.baselineModelVersion())
                .candidateModelName(run.getModelName())
                .candidateModelVersion(run.getModelVersion())
                .featureSnapshotRef(featureSnapshotRef)
                .coverageCount(metrics.coverageCount())
                .differenceRate(metrics.differenceRate())
                .failureRate(metrics.failureRate())
                .detailsJson(toJson(Map.ofEntries(
                        Map.entry("mode", "READ_ONLY_EXECUTED"),
                        Map.entry("sourceSnapshotCount", metrics.sourceSnapshotCount()),
                        Map.entry("failedSnapshotCount", metrics.failedSnapshotCount()),
                        Map.entry("candidateArtifactSha256", run.getArtifactSha256()),
                        Map.entry("candidateFeatureVersion", run.getFeatureVersion()),
                        Map.entry("actualBaselineModelName", baselineIdentity.modelName()),
                        Map.entry("actualBaselineModelVersion", baselineIdentity.modelVersion()),
                        Map.entry("actualBaselineArtifactUri", baselineIdentity.artifactUri()),
                        Map.entry("actualBaselineArtifactSha256", baselineIdentity.artifactSha256()),
                        Map.entry("actualBaselineFeatureVersion", baselineIdentity.featurePreprocessingVersion()),
                        Map.entry("actualBaselineWeightsVersion", baselineIdentity.weightsVersion()))))
                .operator(safe.operator())
                .createdAt(DateTimeUtil.nowUtc())
                .build();
        persistenceService.recordShadowComparison(entity);
        return toShadowSnapshot(entity);
    }

    public List<TrainingRunSnapshot> recentTrainingRuns(int limit) {
        if (trainingRunMapper == null || persistenceService == null) {
            return List.of();
        }
        persistenceService.reconcileExpiredRunning();
        return trainingRunMapper.selectList(new QueryWrapper<ModelTrainingRunEntity>()
                        .orderByDesc("created_at").last("LIMIT " + Math.max(1, Math.min(limit, 100))))
                .stream().map(run -> toSnapshot(run, null)).toList();
    }

    public List<ShadowComparisonSnapshot> recentShadowComparisons(int limit) {
        if (shadowComparisonMapper == null) {
            return List.of();
        }
        return shadowComparisonMapper.selectList(new QueryWrapper<ModelShadowComparisonEntity>()
                        .orderByDesc("created_at").last("LIMIT " + Math.max(1, Math.min(limit, 100))))
                .stream().map(this::toShadowSnapshot).toList();
    }

    private void requireAvailable() {
        if (!properties.getTraining().isEnabled()) {
            throw new BusinessException(BizCode.SERVICE_UNAVAILABLE, "controlled training is disabled");
        }
        if (trainingRunMapper == null || persistenceService == null) {
            throw new BusinessException(BizCode.SERVICE_UNAVAILABLE, "training persistence unavailable");
        }
        long leaseDurationMs = properties.getTraining().getLeaseDurationMs();
        long lifecycleTimeoutMs = properties.getTraining().getTimeoutMs();
        if (leaseDurationMs < 30_000L || leaseDurationMs > 3_600_000L) {
            throw new IllegalStateException("training lease duration is outside the controlled range");
        }
        if (lifecycleTimeoutMs < 30_000L || lifecycleTimeoutMs > 3_600_000L) {
            throw new IllegalStateException("training lifecycle timeout is outside the controlled range");
        }
    }

    private SafeShadowExecutionRequest validateShadowExecutionRequest(ShadowExecutionRequest request, String operator) {
        if (request == null) {
            throw BusinessException.badRequest("shadow execution request is required");
        }
        if (!properties.getTraining().isEnabled()) {
            throw new BusinessException(BizCode.SERVICE_UNAVAILABLE, "controlled training is disabled");
        }
        String trainingRunId = requiredInput(request.trainingRunId(), "trainingRunId");
        String baselineModelName = requiredInput(request.baselineModelName(), "baselineModelName");
        String baselineModelVersion = requiredInput(request.baselineModelVersion(), "baselineModelVersion");
        String timeframe = requiredInput(request.timeframe(), "timeframe");
        if (!MODEL_TIMEFRAME.equals(timeframe)) {
            throw BusinessException.badRequest("unsupported shadow timeframe");
        }
        if (request.start() == null || request.end() == null || !request.start().isBefore(request.end())) {
            throw BusinessException.badRequest("shadow comparison requires an ordered feature snapshot window");
        }
        if (java.time.Duration.between(request.start(), request.end()).toDays() > 31) {
            throw BusinessException.badRequest("shadow comparison window exceeds the controlled range");
        }
        int snapshotLimit = request.snapshotLimit();
        if (snapshotLimit < 1 || snapshotLimit > properties.getTraining().getMaxSamples()) {
            throw BusinessException.badRequest("shadow snapshotLimit is outside the controlled range");
        }
        return new SafeShadowExecutionRequest(trainingRunId, baselineModelName, baselineModelVersion,
                normalizeSymbols(request.symbols()), timeframe, request.start(), request.end(), snapshotLimit,
                blank(operator) ? "system" : operator.trim());
    }

    private SafeRequest validateRequest(TrainingRequest request, String operator) {
        if (request == null) {
            throw BusinessException.badRequest("training request is required");
        }
        String timeframe = requiredInput(request.timeframe(), "timeframe");
        if (!MODEL_TIMEFRAME.equals(timeframe)) {
            throw BusinessException.badRequest("unsupported training timeframe");
        }
        List<String> symbols = normalizeSymbols(request.symbols());
        int lookbackDays = request.lookbackDays();
        if (lookbackDays < properties.getTraining().getMinLookbackDays()
                || lookbackDays > properties.getTraining().getMaxLookbackDays()) {
            throw BusinessException.badRequest("lookbackDays is outside the controlled range");
        }
        int horizonMinutes = request.horizonMinutes();
        if (horizonMinutes != MODEL_HORIZON_MINUTES) {
            throw BusinessException.badRequest("horizonMinutes must be 30 for the initial signal model");
        }
        int sampleLimit = request.sampleLimit();
        if (sampleLimit < properties.getTraining().getMinSamples()
                || sampleLimit > properties.getTraining().getMaxSamples()) {
            throw BusinessException.badRequest("sampleLimit is outside the controlled range");
        }
        String modelName = requiredInput(request.modelName(), "modelName");
        if (!modelName.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw BusinessException.badRequest("modelName contains unsupported characters");
        }
        String modelVersion = requiredInput(request.modelVersion(), "modelVersion");
        if (!modelVersion.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw BusinessException.badRequest("modelVersion contains unsupported characters");
        }
        return new SafeRequest(modelName, modelVersion, timeframe, symbols, lookbackDays, horizonMinutes,
                sampleLimit, blank(operator) ? "system" : operator.trim());
    }

    private List<String> commandArguments(SafeRequest request, Path outputDirectory) {
        return List.of(
                "--source", "clickhouse",
                "--timeframe", request.timeframe(),
                "--symbols", String.join(",", request.symbols()),
                "--lookback-days", String.valueOf(request.lookbackDays()),
                "--horizon-minutes", String.valueOf(request.horizonMinutes()),
                "--limit", String.valueOf(request.sampleLimit()),
                "--min-samples", String.valueOf(properties.getTraining().getMinSamples()),
                "--output-dir", outputDirectory.toString(),
                "--model-name", request.modelName(),
                "--model-version", request.modelVersion(),
                "--role", "candidate",
                "--registered-by", request.operator(),
                "--no-fallback-synthetic");
    }

    private Manifest loadAndValidateManifest(Path outputDirectory, SafeRequest request,
            long lifecycleDeadlineNanos, ControlledModelTrainingExecutor.LeaseCheck leaseCheck) {
        try {
            assertLifecycleUsable(lifecycleDeadlineNanos, leaseCheck);
            Path manifestPath = outputDirectory.resolve("model_registry_manifest.json").normalize();
            if (!manifestPath.startsWith(outputDirectory) || !java.nio.file.Files.isRegularFile(manifestPath)) {
                throw new IllegalStateException("controlled training manifest is unavailable");
            }
            long manifestBytes = java.nio.file.Files.size(manifestPath);
            if (manifestBytes <= 0L || manifestBytes > MAX_MANIFEST_BYTES) {
                throw new IllegalStateException("controlled training manifest exceeds the bounded size");
            }
            byte[] manifestContent = readBounded(
                    manifestPath, MAX_MANIFEST_BYTES, lifecycleDeadlineNanos, leaseCheck);
            Map<String, Object> manifest = OBJECT_MAPPER.readValue(manifestContent, new TypeReference<>() { });
            assertLifecycleUsable(lifecycleDeadlineNanos, leaseCheck);
            Map<String, Object> dataset = object(manifest.get("dataset"));
            Map<String, Object> artifacts = object(manifest.get("artifacts"));
            Map<String, Object> metrics = object(manifest.get("metrics"));
            String source = text(dataset.get("source"));
            String trainingDataset = text(manifest.get("trainingDataset"));
            if (!"clickhouse".equals(source) || synthetic(trainingDataset)) {
                throw new IllegalStateException("synthetic or bootstrap training data is not eligible");
            }
            int sampleCount = number(dataset.get("sampleCount")).intValue();
            if (sampleCount < properties.getTraining().getMinSamples()) {
                throw new IllegalStateException("training dataset does not meet the minimum labeled sample count");
            }
            String featureVersion = required(text(manifest.get("featureVersion")), "manifest.featureVersion");
            String trainingWindow = required(text(manifest.get("trainingWindow")), "manifest.trainingWindow");
            if ("unknown".equalsIgnoreCase(featureVersion) || blank(trainingWindow)) {
                throw new IllegalStateException("training manifest lacks a reproducible feature snapshot");
            }
            if (!request.modelName().equals(text(manifest.get("modelName")))
                    || !request.modelVersion().equals(text(manifest.get("modelVersion")))
                    || !"TRAINED".equals(text(manifest.get("status")))) {
                throw new IllegalStateException("training manifest does not match the controlled request");
            }
            Path rawModelPath = Path.of(required(text(artifacts.get("model")), "manifest.artifacts.model"));
            Path model = (rawModelPath.isAbsolute() ? rawModelPath : outputDirectory.resolve(rawModelPath)).normalize();
            if (!model.startsWith(outputDirectory) || !java.nio.file.Files.isRegularFile(model)) {
                throw new IllegalStateException("training artifact escapes controlled output directory");
            }
            long artifactBytes = java.nio.file.Files.size(model);
            if (artifactBytes <= 0L || artifactBytes > MAX_ARTIFACT_BYTES) {
                throw new IllegalStateException("training artifact exceeds the bounded size");
            }
            String hash = sha256(model, lifecycleDeadlineNanos, leaseCheck);
            if (!hash.equalsIgnoreCase(required(text(artifacts.get("modelSha256")), "manifest.artifacts.modelSha256"))) {
                throw new IllegalStateException("training artifact hash does not match manifest");
            }
            validateLinearModelArtifact(model, request.modelVersion(), lifecycleDeadlineNanos, leaseCheck);
            double accuracy = number(metrics.get("accuracy")).doubleValue();
            if (!Double.isFinite(accuracy) || accuracy < properties.getTraining().getMinAccuracy() || accuracy > 1.0d) {
                throw new IllegalStateException("training scorecard accuracy is outside the eligible range");
            }
            return new Manifest(text(manifest.get("modelName")), text(manifest.get("modelVersion")), featureVersion,
                    trainingWindow, trainingDataset, sampleCount, model.toString(), hash, toJson(metrics), toJson(dataset));
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("controlled training manifest validation failed", ex);
        }
    }

    private void validateLinearModelArtifact(Path model, String expectedVersion,
            long lifecycleDeadlineNanos, ControlledModelTrainingExecutor.LeaseCheck leaseCheck) {
        try {
            JsonNode root = OBJECT_MAPPER.readTree(readBounded(
                    model, MAX_ARTIFACT_BYTES, lifecycleDeadlineNanos, leaseCheck));
            if (root == null || !SignalFeaturePreprocessor.SCHEMA_VERSION.equals(
                    root.path("featurePreprocessingVersion").asText())) {
                throw new IllegalStateException("training artifact preprocessing contract mismatch");
            }
            if (!SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST.equals(
                    root.path("featureSpecDigest").asText())) {
                throw new IllegalStateException("training artifact feature specification mismatch");
            }
            if (!expectedVersion.equals(root.path("version").asText())) {
                throw new IllegalStateException("training artifact model version does not match request");
            }
            if (!"logistic_regression".equals(root.path("modelFamily").asText())) {
                throw new IllegalStateException("training artifact model family is unsupported");
            }
            if (!"UP".equals(root.path("positiveLabel").asText())
                    || !"DOWN".equals(root.path("negativeLabel").asText())) {
                throw new IllegalStateException("training artifact label contract mismatch");
            }
            JsonNode featureNames = root.path("featureNames");
            if (!featureNames.isArray() || !Arrays.equals(
                    OBJECT_MAPPER.convertValue(featureNames, String[].class),
                    SignalFeaturePreprocessor.FEATURE_NAMES)) {
                throw new IllegalStateException("training artifact feature order mismatch");
            }
            JsonNode weights = root.path("linearWeights");
            for (String name : SignalFeaturePreprocessor.FEATURE_NAMES) {
                if (!weights.path(name).isNumber() || !Double.isFinite(weights.path(name).asDouble())) {
                    throw new IllegalStateException("training artifact linear weight is invalid: " + name);
                }
            }
            if (!root.path("bias").isNumber() || !Double.isFinite(root.path("bias").asDouble())) {
                throw new IllegalStateException("training artifact bias is invalid");
            }
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("training artifact JSON validation failed", ex);
        }
    }

    private TrainingRunSnapshot fail(ModelTrainingRunEntity run, Path outputDirectory, TrainingFailure failure) {
        cleanupFailedArtifacts(outputDirectory, run.getRunId());
        persistenceService.fail(run, failure.name(), failure.publicMessage);
        return toSnapshot(run, null);
    }

    private void cleanupFailedArtifacts(Path outputDirectory, String runId) {
        if (outputDirectory == null || !java.nio.file.Files.exists(outputDirectory)) {
            return;
        }
        try (var paths = java.nio.file.Files.walk(outputDirectory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                java.nio.file.Files.deleteIfExists(path);
            }
        } catch (Exception ex) {
            log.warn("训练产物清理失败: runId={}, type={}", runId, ex.getClass().getSimpleName());
        }
    }

    private enum TrainingFailure {
        TRAINING_TIMEOUT("训练超过执行期限"),
        TRAINING_LEASE_EXPIRED("训练任务执行权已过期"),
        TRAINING_EXECUTION_FAILED("训练进程执行失败"),
        NOT_SCHEDULED("训练进程未成功完成"),
        TRAINING_REGISTRATION_FAILED("候选模型注册失败"),
        TRAINING_ARTIFACT_INVALID("训练产物未通过校验");

        private final String publicMessage;

        TrainingFailure(String publicMessage) {
            this.publicMessage = publicMessage;
        }

        private static String messageFor(String code) {
            for (TrainingFailure failure : values()) {
                if (failure.name().equals(code)) {
                    return failure.publicMessage;
                }
            }
            return "训练未成功完成";
        }
    }

    private Path controlledArtifactRoot(Path repositoryRoot) {
        Path normalizedRepositoryRoot = repositoryRoot.toAbsolutePath().normalize();
        Path configured = Path.of(required(properties.getTraining().getArtifactRoot(), "training.artifactRoot"));
        if (configured.isAbsolute()) {
            throw new IllegalStateException("training artifact root must be repository-relative");
        }
        Path root = normalizedRepositoryRoot.resolve(configured).normalize();
        if (!root.startsWith(normalizedRepositoryRoot)) {
            throw new IllegalStateException("training artifact root escapes repository root");
        }
        return root;
    }

    private Path resolveRepositoryRoot() {
        Path current = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        if (java.nio.file.Files.isRegularFile(current.resolve("tools/model/train_signal_model.py"))) {
            return current;
        }
        Path parent = current.getParent();
        if (parent != null && java.nio.file.Files.isRegularFile(parent.resolve("tools/model/train_signal_model.py"))) {
            return parent;
        }
        throw new IllegalStateException("repository root with controlled training entry point is unavailable");
    }

    private List<String> normalizeSymbols(List<String> symbols) {
        if (symbols == null || symbols.isEmpty() || symbols.size() > 10) {
            throw BusinessException.badRequest("symbols must contain between one and ten configured symbols");
        }
        List<String> configured = properties.getSymbols() == null ? List.of() : properties.getSymbols();
        List<String> normalized = new ArrayList<>();
        for (String symbol : symbols) {
            String value = requiredInput(symbol, "symbol").toUpperCase(java.util.Locale.ROOT);
            if (!configured.contains(value) || normalized.contains(value)) {
                throw BusinessException.badRequest("symbol is not eligible for controlled training");
            }
            normalized.add(value);
        }
        normalized.sort(Comparator.naturalOrder());
        return List.copyOf(normalized);
    }

    private byte[] readBounded(Path path, long maximumBytes, long lifecycleDeadlineNanos,
            ControlledModelTrainingExecutor.LeaseCheck leaseCheck) throws Exception {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        try (var input = java.nio.file.Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            long total = 0L;
            int read;
            while ((read = input.read(buffer)) >= 0) {
                assertLifecycleUsable(lifecycleDeadlineNanos, leaseCheck);
                total = Math.addExact(total, read);
                if (total > maximumBytes) {
                    throw new IllegalStateException("controlled training file exceeds the bounded size");
                }
                output.write(buffer, 0, read);
            }
        }
        assertLifecycleUsable(lifecycleDeadlineNanos, leaseCheck);
        return output.toByteArray();
    }

    private String sha256(Path path, long lifecycleDeadlineNanos,
            ControlledModelTrainingExecutor.LeaseCheck leaseCheck) throws Exception {
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        try (var input = java.nio.file.Files.newInputStream(path)) {
            byte[] bytes = new byte[8192];
            int read;
            while ((read = input.read(bytes)) >= 0) {
                assertLifecycleUsable(lifecycleDeadlineNanos, leaseCheck);
                digest.update(bytes, 0, read);
            }
        }
        assertLifecycleUsable(lifecycleDeadlineNanos, leaseCheck);
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    private void assertLifecycleUsable(long lifecycleDeadlineNanos,
            ControlledModelTrainingExecutor.LeaseCheck leaseCheck) {
        if (System.nanoTime() >= lifecycleDeadlineNanos) {
            throw new TrainingLifecycleTimeoutException(
                    "controlled training exceeded its full lifecycle timeout");
        }
        leaseCheck.assertUsable();
    }

    private String sha256(Path path) throws Exception {
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        try (var input = java.nio.file.Files.newInputStream(path)) {
            byte[] bytes = new byte[8192];
            int read;
            while ((read = input.read(bytes)) >= 0) {
                digest.update(bytes, 0, read);
            }
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    private TrainingRunSnapshot toSnapshot(ModelTrainingRunEntity run,
            ModelVersionRegistry.PhysicalModelRegistryEntry registry) {
        return new TrainingRunSnapshot(run.getRunId(), run.getStatus(), run.getModelName(), run.getModelVersion(),
                run.getTrainingDataset(), run.getTrainingWindow(), run.getFeatureVersion(), run.getSampleCount(),
                run.getArtifactUri(), run.getArtifactSha256(), run.getScorecardJson(), run.getFailureCode(),
                "FAILED".equals(run.getStatus()) ? TrainingFailure.messageFor(run.getFailureCode()) : null,
                run.getOperator(), run.getCreatedAt(), run.getCompletedAt(), registry);
    }

    private ShadowComparisonSnapshot toShadowSnapshot(ModelShadowComparisonEntity entity) {
        return new ShadowComparisonSnapshot(entity.getComparisonId(), entity.getTrainingRunId(),
                entity.getBaselineModelName(), entity.getBaselineModelVersion(), entity.getCandidateModelName(),
                entity.getCandidateModelVersion(), entity.getFeatureSnapshotRef(), entity.getCoverageCount(),
                entity.getDifferenceRate(), entity.getFailureRate(), entity.getDetailsJson(), entity.getOperator(),
                entity.getCreatedAt());
    }

    private static Map<String, Object> object(Object value) {
        return value instanceof Map<?, ?> raw
                ? raw.entrySet().stream().collect(java.util.stream.Collectors.toMap(
                        item -> String.valueOf(item.getKey()), Map.Entry::getValue, (left, right) -> right,
                        java.util.LinkedHashMap::new))
                : Map.of();
    }

    private static Number number(Object value) {
        if (value instanceof Number number) {
            return number;
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (Exception ex) {
            throw new IllegalStateException("training manifest contains a non-numeric required metric");
        }
    }

    private static boolean synthetic(String value) {
        String normalized = value == null ? "" : value.toLowerCase(java.util.Locale.ROOT);
        return normalized.contains("synthetic") || normalized.contains("bootstrap");
    }

    private static String requiredInput(String value, String field) {
        if (blank(value)) {
            throw BusinessException.badRequest(field + " is required");
        }
        return value.trim();
    }

    private static String required(String value, String field) {
        if (blank(value)) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String toJson(Object value) {
        try {
            return OBJECT_MAPPER.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("controlled training audit serialization failed", ex);
        }
    }

    final class TrainingLifecycleLease implements AutoCloseable {
        private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(
                Thread.ofVirtual().name("model-training-lease-", 0).factory());
        private final java.util.concurrent.atomic.AtomicBoolean closed =
                new java.util.concurrent.atomic.AtomicBoolean();
        private final AtomicReference<TrainingLeaseLostException> authoritativeLoss = new AtomicReference<>();
        private final AtomicReference<RuntimeException> lastRenewalError = new AtomicReference<>();
        private final AtomicLong confirmedLocalLeaseExpiryNanos;
        private final String runId;
        private final String leaseToken;
        private final long leaseDurationMs;
        private final long deadlineNanos;

        TrainingLifecycleLease(String runId, String leaseToken, long leaseDurationMs,
                long initialLeaseExpiryNanos, long deadlineNanos) {
            this.runId = runId;
            this.leaseToken = leaseToken;
            this.leaseDurationMs = leaseDurationMs;
            this.confirmedLocalLeaseExpiryNanos = new AtomicLong(
                    Math.min(initialLeaseExpiryNanos, deadlineNanos));
            this.deadlineNanos = deadlineNanos;
            long intervalMs = Math.max(1_000L, leaseDurationMs / 3L);
            heartbeat.scheduleWithFixedDelay(this::renew, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        }

        void renew() {
            if (closed.get() || authoritativeLoss.get() != null || System.nanoTime() >= deadlineNanos) {
                return;
            }
            long attemptStartedNanos = System.nanoTime();
            try {
                if (!persistenceService.renewLease(runId, leaseToken, leaseDurationMs)) {
                    authoritativeLoss.compareAndSet(null, new TrainingLeaseLostException(
                            "controlled training lease is no longer owned"));
                    return;
                }
                long conservativeExpiry = saturatedAdd(attemptStartedNanos,
                        TimeUnit.MILLISECONDS.toNanos(leaseDurationMs));
                confirmedLocalLeaseExpiryNanos.accumulateAndGet(
                        Math.min(conservativeExpiry, deadlineNanos), Math::max);
                lastRenewalError.set(null);
            } catch (RuntimeException ex) {
                lastRenewalError.set(ex);
            }
        }

        void assertUsable() {
            long now = System.nanoTime();
            if (now >= deadlineNanos) {
                throw new TrainingLifecycleTimeoutException(
                        "controlled training exceeded its full lifecycle timeout");
            }
            TrainingLeaseLostException loss = authoritativeLoss.get();
            if (loss != null) {
                throw loss;
            }
            if (now < confirmedLocalLeaseExpiryNanos.get()) {
                return;
            }
            RuntimeException renewalError = lastRenewalError.get();
            throw new TrainingRenewalInconclusiveException(
                    "controlled training lease renewal could not be confirmed before local expiry",
                    renewalError);
        }

        void assertOwned() {
            renew();
            assertUsable();
        }

        private long saturatedAdd(long left, long right) {
            try {
                return Math.addExact(left, right);
            } catch (ArithmeticException ex) {
                return Long.MAX_VALUE;
            }
        }

        @Override
        public void close() {
            closed.set(true);
            heartbeat.shutdownNow();
        }

        boolean isClosed() {
            return closed.get() && heartbeat.isShutdown();
        }
    }

    public static final class TrainingLeaseLostException extends IllegalStateException {
        public TrainingLeaseLostException(String message) {
            super(message);
        }
    }

    public static final class TrainingRenewalInconclusiveException extends IllegalStateException {
        public TrainingRenewalInconclusiveException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    static final class TrainingLifecycleTimeoutException extends IllegalStateException {
        TrainingLifecycleTimeoutException(String message) {
            super(message);
        }
    }

    public record TrainingRequest(String modelName, String modelVersion, String timeframe, List<String> symbols,
            int lookbackDays, int horizonMinutes, int sampleLimit) {
    }

    public record ShadowExecutionRequest(String trainingRunId, String baselineModelName, String baselineModelVersion,
            List<String> symbols, String timeframe, java.time.LocalDateTime start, java.time.LocalDateTime end,
            int snapshotLimit) {
    }

    public record TrainingRunSnapshot(String runId, String status, String modelName, String modelVersion,
            String trainingDataset, String trainingWindow, String featureVersion, Integer sampleCount,
            String artifactUri, String artifactSha256, String scorecardJson, String failureCode,
            String failureReason, String operator, LocalDateTime createdAt, LocalDateTime completedAt,
            ModelVersionRegistry.PhysicalModelRegistryEntry registryEntry) {
    }

    public record ShadowComparisonSnapshot(String comparisonId, String trainingRunId, String baselineModelName,
            String baselineModelVersion, String candidateModelName, String candidateModelVersion,
            String featureSnapshotRef, Integer coverageCount, Double differenceRate, Double failureRate,
            String detailsJson, String operator, LocalDateTime createdAt) {
    }

    private record SafeRequest(String modelName, String modelVersion, String timeframe, List<String> symbols,
            int lookbackDays, int horizonMinutes, int sampleLimit, String operator) {
    }

    private record SafeShadowExecutionRequest(String trainingRunId, String baselineModelName,
            String baselineModelVersion, List<String> symbols, String timeframe, java.time.LocalDateTime start,
            java.time.LocalDateTime end, int snapshotLimit, String operator) {
    }

    private record Manifest(String modelName, String modelVersion, String featureVersion, String trainingWindow,
            String trainingDataset, int sampleCount, String artifactUri, String artifactSha256,
            String metricsJson, String datasetJson) {
    }
}
