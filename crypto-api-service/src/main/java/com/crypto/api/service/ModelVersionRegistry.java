package com.crypto.api.service;

import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.config.ModelProperties;
import com.crypto.api.entity.ModelRegistryAudit;
import com.crypto.api.entity.ModelRegistryEntryEntity;
import com.crypto.api.repository.ModelRegistryAuditMapper;
import com.crypto.api.repository.ModelRegistryEntryMapper;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 统一管理模型信号持久化所需的模型版本、特征版本与物理产物生命周期。
 */
@Slf4j
@Service
public class ModelVersionRegistry {

    private static final Pattern SAFE_TIMEFRAME = Pattern.compile("^[0-9]+[mhd]$");
    private static final String PHYSICAL_REGISTRY_READ_FAILED_REASON = "physicalRegistry.readFailed";
    private static final Set<String> REGISTRATION_STATUSES = Set.of("REGISTERED", "TRAINED", "CANDIDATE");
    private static final Set<String> APPROVABLE_STATUSES = Set.of("CANDIDATE");

    private final ModelProperties properties;
    private final ModelRegistryEntryMapper registryEntryMapper;
    private final ModelRegistryAuditMapper registryAuditMapper;

    @Autowired
    public ModelVersionRegistry(ModelProperties properties,
            ObjectProvider<ModelRegistryEntryMapper> registryEntryMapper,
            ObjectProvider<ModelRegistryAuditMapper> registryAuditMapper) {
        this.properties = properties;
        this.registryEntryMapper = registryEntryMapper == null ? null : registryEntryMapper.getIfAvailable();
        this.registryAuditMapper = registryAuditMapper == null ? null : registryAuditMapper.getIfAvailable();
    }

    public ModelVersionRegistry(ModelProperties properties) {
        this.properties = properties;
        this.registryEntryMapper = null;
        this.registryAuditMapper = null;
    }

    ModelVersionRegistry(ModelProperties properties,
            ModelRegistryEntryMapper registryEntryMapper,
            ModelRegistryAuditMapper registryAuditMapper) {
        this.properties = properties;
        this.registryEntryMapper = registryEntryMapper;
        this.registryAuditMapper = registryAuditMapper;
    }

    public String featureVersion() {
        return blankTo(properties.getFeatureVersion(), "technical-1m");
    }

    public String featureVersion(String timeframe) {
        String base = featureVersion();
        String safeTimeframe = timeframe == null || timeframe.isBlank() ? "1m" : timeframe.trim();
        if ("1m".equalsIgnoreCase(safeTimeframe)) {
            return base;
        }
        if (base.contains("-1m-")) {
            return base.replace("-1m-", "-" + safeTimeframe + "-");
        }
        return base + "." + safeTimeframe;
    }

    public String modelVersion(String modelName) {
        ModelRegistryEntryEntity physicalEntry = findPhysicalEntry(modelName);
        if (physicalEntry != null && !isBlank(physicalEntry.getModelVersion())) {
            return physicalEntry.getModelVersion().trim();
        }
        if (same(modelName, properties.getCanaryModelName())) {
            return blankTo(properties.getCanaryModelVersion(), modelName + "-unversioned");
        }
        if (same(modelName, properties.getBaselineModelName())) {
            return blankTo(properties.getBaselineModelVersion(), modelName + "-unversioned");
        }
        return blankTo(modelName, "unknown-model") + "-unversioned";
    }

    public String trainingWindow(String modelName) {
        ModelRegistryEntryEntity physicalEntry = findPhysicalEntry(modelName);
        if (physicalEntry != null && !isBlank(physicalEntry.getTrainingWindow())) {
            return physicalEntry.getTrainingWindow().trim();
        }
        if (same(modelName, properties.getCanaryModelName())) {
            return blankTo(properties.getCanaryTrainingWindow(), "training-window-unavailable");
        }
        if (same(modelName, properties.getBaselineModelName())) {
            return blankTo(properties.getBaselineTrainingWindow(), "deterministic-rule-spec");
        }
        return "unknown-training-window";
    }

    /**
     * 返回已批准并处于 ACTIVE 状态的真实工件摘要。
     *
     * <p>启用物理注册表时，读取失败或找不到 ACTIVE 记录都返回空值，不能悄悄
     * 使用配置文件中的候选摘要绕过审批；只有没有配置持久注册表的本地模式才
     * 使用配置种子。</p>
     */
    public String artifactSha256(String modelName) {
        if (isBlank(modelName)) {
            return "";
        }
        if (registryEntryMapper != null) {
            try {
                ModelRegistryEntryEntity entry = registryEntryMapper.selectOne(
                        new QueryWrapper<ModelRegistryEntryEntity>()
                                .eq("model_name", modelName.trim())
                                .eq("status", "ACTIVE")
                                .orderByDesc("promoted_at")
                                .orderByDesc("updated_at")
                                .last("LIMIT 1"));
                return entry == null ? "" : blankTo(entry.getArtifactSha256(), "");
            } catch (Exception ex) {
                log.warn("Read active model artifact identity failed: {}", ex.getMessage());
                return "";
            }
        }
        if (same(modelName, properties.getBaselineModelName())) {
            return blankTo(properties.getBaselineArtifactSha256(), "");
        }
        if (same(modelName, properties.getCanaryModelName())) {
            return blankTo(properties.getCanaryArtifactSha256(), "");
        }
        return "";
    }

    public record InferenceIdentity(String modelVersion, String trainingWindow, String artifactSha256) {}

    /** 单次读取绑定推断工件与记账版本；读取失败向调度器传播。 */
    public InferenceIdentity inferenceIdentity(String modelName) {
        ModelRegistryEntryEntity entry = registryEntryMapper == null || isBlank(modelName) ? null
                : registryEntryMapper.selectOne(new QueryWrapper<ModelRegistryEntryEntity>()
                        .eq("model_name", modelName.trim()).eq("status", "ACTIVE")
                        .orderByDesc("promoted_at").orderByDesc("updated_at").last("LIMIT 1"));
        if (entry != null) {
            if (isBlank(entry.getModelVersion()) || isBlank(entry.getTrainingWindow())) {
                throw new IllegalStateException("Active model registry identity is incomplete");
            }
            return new InferenceIdentity(entry.getModelVersion().trim(), entry.getTrainingWindow().trim(),
                    blankTo(entry.getArtifactSha256(), ""));
        }
        boolean canary = same(modelName, properties.getCanaryModelName());
        return new InferenceIdentity(
                blankTo(canary ? properties.getCanaryModelVersion() : properties.getBaselineModelVersion(), modelName + "-unversioned"),
                blankTo(canary ? properties.getCanaryTrainingWindow() : properties.getBaselineTrainingWindow(),
                        canary ? "training-window-unavailable" : "deterministic-rule-spec"),
                registryEntryMapper != null ? "" : blankTo(canary ? properties.getCanaryArtifactSha256() : properties.getBaselineArtifactSha256(), ""));
    }

    public RegistryReadiness evaluateReadiness() {
        List<String> reasons = new ArrayList<>();
        PhysicalRegistryReadResult physicalRead = physicalRows();
        List<ModelRegistryEntryEntity> physicalRows = physicalRead.rows();
        List<ModelRegistryEntry> models = physicalRows.isEmpty()
                ? configEntries()
                : physicalRows.stream()
                        .map(entry -> modelEntry(entry.getRole(), entry.getModelName(), entry.getModelVersion(),
                                entry.getTrainingWindow()))
                        .toList();
        if (!isBlank(physicalRead.failureReason())) {
            reasons.add(physicalRead.failureReason());
        }

        for (ModelRegistryEntry entry : models) {
            if (isBlank(entry.modelName())) {
                reasons.add(entry.role() + ".modelName=blank");
            }
            if (isBlank(entry.modelVersion())) {
                reasons.add(entry.role() + ".modelVersion=blank");
            }
            if (isBlank(entry.trainingWindow())) {
                reasons.add(entry.role() + ".trainingWindow=blank");
            }
        }

        String featureVersion = blankTo(properties.getFeatureVersion(), "");
        if (isBlank(featureVersion)) {
            reasons.add("featureVersion=blank");
        }

        List<String> timeframes = featureTimeframes();
        if (timeframes.isEmpty()) {
            reasons.add("featureTimeframes=empty");
        }
        for (String timeframe : timeframes) {
            if (!SAFE_TIMEFRAME.matcher(timeframe).matches()) {
                reasons.add("featureTimeframe.invalid=" + timeframe);
            }
        }
        if (same(properties.getBaselineModelName(), properties.getCanaryModelName())) {
            reasons.add("modelName.duplicate=baseline,canary");
        }
        if (Double.isNaN(properties.getCanaryRatio()) || properties.getCanaryRatio() < 0.0d
                || properties.getCanaryRatio() > 1.0d) {
            reasons.add("canaryRatio.invalid=" + properties.getCanaryRatio());
        }
        if (!physicalRows.isEmpty()) {
            List<PhysicalModelRegistryEntry> physicalEntries = physicalRows.stream()
                    .map(this::toPhysicalEntry)
                    .toList();
            reasons.addAll(physicalReadinessReasons(physicalEntries));
        }

        boolean ready = reasons.isEmpty();
        return new RegistryReadiness(
                ready,
                ready ? "PASS" : "FAIL",
                featureVersion,
                timeframes,
                models,
                reasons);
    }

    public List<String> featureTimeframes() {
        List<String> configured = properties.getFeatureTimeframes();
        if (configured == null || configured.isEmpty()) {
            return List.of("1m");
        }
        return configured.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }

    public PhysicalRegistrySnapshot physicalRegistrySnapshot(int auditLimit) {
        long evaluatedAt = System.currentTimeMillis();
        if (registryEntryMapper == null) {
            RegistryReadiness readiness = evaluateReadiness();
            return new PhysicalRegistrySnapshot(
                    false,
                    readiness.ready(),
                    "CONFIG_ONLY",
                    configPhysicalEntries(),
                    List.of(),
                    List.of("physical-registry-mapper-unavailable"),
                    evaluatedAt);
        }
        try {
            PhysicalRegistryReadResult physicalRead = physicalRows();
            List<ModelRegistryEntryEntity> rows = physicalRead.rows();
            List<PhysicalModelRegistryEntry> entries = rows.stream()
                    .map(this::toPhysicalEntry)
                    .toList();
            List<ModelRegistryAuditRecord> audits = recentAudits(auditLimit);
            List<String> reasons = new ArrayList<>();
            if (!isBlank(physicalRead.failureReason())) {
                reasons.add(physicalRead.failureReason());
            }
            reasons.addAll(physicalReadinessReasons(entries));
            boolean ready = reasons.isEmpty();
            return new PhysicalRegistrySnapshot(
                    true,
                    ready,
                    ready ? "PASS" : "FAIL",
                    entries,
                    audits,
                    reasons,
                    evaluatedAt);
        } catch (Exception ex) {
            log.warn("Evaluate physical model registry failed: {}", ex.getMessage());
            RegistryReadiness readiness = evaluateReadiness();
            return new PhysicalRegistrySnapshot(
                    false,
                    readiness.ready(),
                    "CONFIG_FALLBACK",
                    configPhysicalEntries(),
                    List.of(),
                    List.of(PHYSICAL_REGISTRY_READ_FAILED_REASON),
                    evaluatedAt);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public PhysicalModelRegistryEntry registerModelArtifact(ModelRegistryRegistration registration) {
        ModelRegistryRegistration safe = sanitizeRegistration(registration);
        if ("CANDIDATE".equals(safe.status()) || "candidate".equals(safe.role())) {
            throw BusinessException.badRequest(
                    "candidate registration requires a validated controlled training run");
        }
        return registerSanitized(safe);
    }

    PhysicalModelRegistryEntry registerControlledCandidate(ModelRegistryRegistration registration, String trainingRunId) {
        ModelRegistryRegistration safe = sanitizeRegistration(registration);
        if (!"CANDIDATE".equals(safe.status()) || !"candidate".equals(safe.role()) || isBlank(trainingRunId)) {
            throw new IllegalArgumentException("controlled candidate registration requires its training run id");
        }
        return registerSanitized(new ModelRegistryRegistration(
                safe.role(), safe.modelName(), safe.modelVersion(), safe.featureVersion(), safe.trainingWindow(),
                safe.artifactUri(), safe.artifactSha256(), safe.trainingDataset(), safe.metricsJson(), safe.status(),
                safe.operator(), safe.reason() + "; trainingRunId=" + trainingRunId.trim()));
    }

    private PhysicalModelRegistryEntry registerSanitized(ModelRegistryRegistration safe) {
        if (registryEntryMapper == null) {
            throw new BusinessException(BizCode.SERVICE_UNAVAILABLE, "模型注册服务暂不可用");
        }
        LocalDateTime now = DateTimeUtil.nowUtc();
        ModelRegistryEntryEntity existing = registryEntryMapper.selectOne(
                new QueryWrapper<ModelRegistryEntryEntity>()
                        .eq("role", safe.role())
                        .eq("model_name", safe.modelName())
                        .eq("model_version", safe.modelVersion())
                        .last("LIMIT 1 FOR UPDATE"));
        if (existing != null) {
            if (!REGISTRATION_STATUSES.contains(normalizeStatus(existing.getStatus()))) {
                throw BusinessException.conflict("model registry entry cannot be changed through registration from status "
                        + normalizeStatus(existing.getStatus()));
            }
            if (!sameRegistration(existing, safe)) {
                throw BusinessException.conflict(
                        "model registry version is immutable; use a new modelVersion for different artifact or provenance");
            }
            return toPhysicalEntry(existing);
        }
        ModelRegistryEntryEntity entry = ModelRegistryEntryEntity.builder()
                .role(safe.role())
                .modelName(safe.modelName())
                .modelVersion(safe.modelVersion())
                .createdAt(now)
                .build();
        entry.setFeatureVersion(safe.featureVersion());
        entry.setTrainingWindow(safe.trainingWindow());
        entry.setArtifactUri(safe.artifactUri());
        entry.setArtifactSha256(safe.artifactSha256());
        entry.setTrainingDataset(safe.trainingDataset());
        entry.setMetricsJson(safe.metricsJson());
        entry.setStatus(safe.status());
        entry.setRegisteredBy(safe.operator());
        entry.setPromotedAt(null);
        entry.setUpdatedAt(now);
        int inserted = registryEntryMapper.insert(entry);
        requireRegistryMutation(inserted, "model registry entry could not be persisted");
        persistAudit(entry, "REGISTERED", safe.reason(), safe.operator());
        return toPhysicalEntry(entry);
    }

    @Transactional(rollbackFor = Exception.class)
    public ModelRegistryTransitionResult approveModelArtifact(ModelRegistryTransitionRequest request) {
        ensurePhysicalRegistryAvailable();
        ModelRegistryTransitionRequest safe = sanitizeTransitionRequest(request, "model artifact approved");
        LocalDateTime now = DateTimeUtil.nowUtc();
        ModelRegistryEntryEntity entry = requirePhysicalEntry(safe);
        requireStatus(entry, "approve", APPROVABLE_STATUSES);
        entry.setStatus("APPROVED");
        entry.setUpdatedAt(now);
        requireRegistryMutation(registryEntryMapper.updateById(entry), "model registry approval could not be persisted");
        persistAudit(entry, "APPROVED", safe.reason(), safe.operator());
        return new ModelRegistryTransitionResult(
                "APPROVE",
                toPhysicalEntry(entry),
                List.of(),
                safe.reason(),
                safe.operator(),
                now);
    }

    @Transactional(rollbackFor = Exception.class)
    public ModelRegistryTransitionResult promoteModelArtifact(ModelRegistryTransitionRequest request) {
        ensurePhysicalRegistryAvailable();
        ModelRegistryTransitionRequest safe = sanitizeTransitionRequest(request, "model artifact promoted");
        LocalDateTime now = DateTimeUtil.nowUtc();
        ModelRegistryEntryEntity entry = requirePhysicalEntry(safe);
        requireStatus(entry, "promote", Set.of("APPROVED"));
        List<PhysicalModelRegistryEntry> retired = retireActivePeers(entry, safe.reason(), safe.operator(), now);
        entry.setStatus("ACTIVE");
        entry.setPromotedAt(now);
        entry.setUpdatedAt(now);
        requireRegistryMutation(registryEntryMapper.updateById(entry), "model registry promotion could not be persisted");
        persistAudit(entry, "PROMOTED", safe.reason(), safe.operator());
        return new ModelRegistryTransitionResult(
                "PROMOTE",
                toPhysicalEntry(entry),
                retired,
                safe.reason(),
                safe.operator(),
                now);
    }

    @Transactional(rollbackFor = Exception.class)
    public ModelRegistryTransitionResult rollbackModelArtifact(ModelRegistryTransitionRequest request) {
        ensurePhysicalRegistryAvailable();
        ModelRegistryTransitionRequest safe = sanitizeTransitionRequest(request, "model artifact rollback");
        LocalDateTime now = DateTimeUtil.nowUtc();
        ModelRegistryEntryEntity entry = requirePhysicalEntry(safe);
        requireStatus(entry, "rollback", Set.of("RETIRED"));
        List<PhysicalModelRegistryEntry> retired = retireActivePeers(entry, safe.reason(), safe.operator(), now);
        entry.setStatus("ACTIVE");
        entry.setPromotedAt(now);
        entry.setUpdatedAt(now);
        requireRegistryMutation(registryEntryMapper.updateById(entry), "model registry rollback could not be persisted");
        persistAudit(entry, "ROLLED_BACK", safe.reason(), safe.operator());
        return new ModelRegistryTransitionResult(
                "ROLLBACK",
                toPhysicalEntry(entry),
                retired,
                safe.reason(),
                safe.operator(),
                now);
    }

    /** 只允许热加载已经完成审批并处于 ACTIVE 状态的不可变制品。 */
    public PhysicalModelRegistryEntry requireActiveArtifact(String artifactUri) {
        ensurePhysicalRegistryAvailable();
        String safeUri = required(artifactUri, "artifactUri");
        ModelRegistryEntryEntity entry = registryEntryMapper.selectOne(
                new QueryWrapper<ModelRegistryEntryEntity>()
                        .eq("artifact_uri", safeUri)
                        .eq("status", "ACTIVE")
                        .orderByDesc("promoted_at")
                        .last("LIMIT 1"));
        if (entry == null) {
            throw new IllegalStateException("model artifact is not ACTIVE in the physical registry");
        }
        return toPhysicalEntry(entry);
    }

    private ModelRegistryRegistration sanitizeRegistration(ModelRegistryRegistration registration) {
        if (registration == null) {
            throw BusinessException.badRequest("model registry registration is required");
        }
        String role = blankTo(registration.role(), "canary").toLowerCase(Locale.ROOT);
        if (!List.of("baseline", "canary", "candidate", "shadow").contains(role)) {
            throw BusinessException.badRequest("unsupported model registry role: " + role);
        }
        String modelName = required(registration.modelName(), "modelName");
        String modelVersion = required(registration.modelVersion(), "modelVersion");
        String featureVersion = required(registration.featureVersion(), "featureVersion");
        String trainingWindow = required(registration.trainingWindow(), "trainingWindow");
        String artifactUri = required(registration.artifactUri(), "artifactUri");
        String artifactSha256 = required(registration.artifactSha256(), "artifactSha256");
        String trainingDataset = required(registration.trainingDataset(), "trainingDataset");
        String status = blankTo(registration.status(), "REGISTERED").toUpperCase(Locale.ROOT);
        if (!REGISTRATION_STATUSES.contains(status)) {
            throw BusinessException.badRequest("unsupported model registry registration status: " + status);
        }
        String operator = blankTo(registration.operator(), "system");
        String metricsJson = blankTo(registration.metricsJson(), "{}");
        String reason = blankTo(registration.reason(), "model artifact registration");
        return new ModelRegistryRegistration(
                role, modelName, modelVersion, featureVersion, trainingWindow, artifactUri,
                artifactSha256, trainingDataset, metricsJson, status, operator, reason);
    }

    private ModelRegistryTransitionRequest sanitizeTransitionRequest(ModelRegistryTransitionRequest request,
            String defaultReason) {
        if (request == null) {
            throw BusinessException.badRequest("model registry transition request is required");
        }
        String role = blankTo(request.role(), "").toLowerCase(Locale.ROOT);
        if (!role.isBlank() && !List.of("baseline", "canary", "candidate", "shadow").contains(role)) {
            throw BusinessException.badRequest("unsupported model registry role: " + role);
        }
        String modelName = required(request.modelName(), "modelName");
        String modelVersion = required(request.modelVersion(), "modelVersion");
        String operator = blankTo(request.operator(), "mlops");
        String reason = blankTo(request.reason(), defaultReason);
        return new ModelRegistryTransitionRequest(role, modelName, modelVersion, operator, reason);
    }

    private void ensurePhysicalRegistryAvailable() {
        if (registryEntryMapper == null) {
            throw new BusinessException(BizCode.SERVICE_UNAVAILABLE, "模型注册服务暂不可用");
        }
    }

    private ModelRegistryEntryEntity requirePhysicalEntry(ModelRegistryTransitionRequest request) {
        QueryWrapper<ModelRegistryEntryEntity> query = new QueryWrapper<ModelRegistryEntryEntity>()
                            .eq("model_name", request.modelName())
                            .eq("model_version", request.modelVersion())
                            .orderByDesc("updated_at")
                            .last("LIMIT 2 FOR UPDATE");
        if (!isBlank(request.role())) {
            query.eq("role", request.role());
        }
        List<ModelRegistryEntryEntity> rows = registryEntryMapper.selectList(query);
        if (rows == null || rows.isEmpty()) {
            throw BusinessException.notFound("模型注册记录");
        }
        if (rows.size() > 1) {
            throw BusinessException.badRequest("model registry entry is ambiguous; role is required");
        }
        return rows.get(0);
    }

    private void requireStatus(ModelRegistryEntryEntity entry, String action, Set<String> allowedStatuses) {
        String currentStatus = normalizeStatus(entry == null ? null : entry.getStatus());
        if (!allowedStatuses.contains(currentStatus)) {
            throw BusinessException.conflict("model registry action " + action + " requires status "
                    + allowedStatuses + " but was " + currentStatus);
        }
    }

    private String normalizeStatus(String status) {
        return blankTo(status, "UNKNOWN").toUpperCase(Locale.ROOT);
    }

    private List<PhysicalModelRegistryEntry> retireActivePeers(ModelRegistryEntryEntity target,
            String reason,
            String operator,
            LocalDateTime now) {
        String role = blankTo(target.getRole(), "");
        if (role.isBlank()) {
            return List.of();
        }
        List<ModelRegistryEntryEntity> peers = registryEntryMapper.selectList(
                new QueryWrapper<ModelRegistryEntryEntity>()
                        .eq("role", role)
                        .eq("status", "ACTIVE")
                        .last("FOR UPDATE"));
        if (peers == null || peers.isEmpty()) {
            return List.of();
        }
        List<PhysicalModelRegistryEntry> retired = new ArrayList<>();
        for (ModelRegistryEntryEntity peer : peers) {
            if (sameRegistryEntry(peer, target)) {
                continue;
            }
            peer.setStatus("RETIRED");
            peer.setUpdatedAt(now);
            requireRegistryMutation(registryEntryMapper.updateById(peer),
                    "active model registry peer could not be retired");
            persistAudit(peer, "RETIRED",
                    "superseded by " + target.getModelName() + "/" + target.getModelVersion()
                            + "; " + blankTo(reason, "model promotion"),
                    operator);
            retired.add(toPhysicalEntry(peer));
        }
        return retired;
    }

    private List<ModelRegistryEntry> configEntries() {
        return List.of(
                modelEntry("baseline", properties.getBaselineModelName(), properties.getBaselineModelVersion(),
                        properties.getBaselineTrainingWindow()),
                modelEntry("canary", properties.getCanaryModelName(), properties.getCanaryModelVersion(),
                        properties.getCanaryTrainingWindow())
        );
    }

    private PhysicalRegistryReadResult physicalRows() {
        if (registryEntryMapper == null) {
            return new PhysicalRegistryReadResult(List.of(), null);
        }
        try {
            List<ModelRegistryEntryEntity> rows = registryEntryMapper.selectList(
                    new QueryWrapper<ModelRegistryEntryEntity>()
                            .orderByAsc("role")
                            .orderByDesc("updated_at"));
            if (rows == null || rows.isEmpty()) {
                bootstrapPhysicalRegistry();
                rows = registryEntryMapper.selectList(
                        new QueryWrapper<ModelRegistryEntryEntity>()
                                .orderByAsc("role")
                                .orderByDesc("updated_at"));
            }
            return new PhysicalRegistryReadResult(rows == null ? List.of() : rows, null);
        } catch (Exception ex) {
            log.warn("Read physical model registry failed: {}", ex.getMessage());
            return new PhysicalRegistryReadResult(List.of(), PHYSICAL_REGISTRY_READ_FAILED_REASON);
        }
    }

    private void bootstrapPhysicalRegistry() {
        if (registryEntryMapper == null) {
            return;
        }
        for (ModelRegistryEntryEntity seed : configSeedEntities()) {
            requireRegistryMutation(registryEntryMapper.insert(seed),
                    "bootstrap model registry entry could not be persisted");
            persistAudit(seed, "BOOTSTRAPPED", "configuration bootstrap");
        }
    }

    private void requireRegistryMutation(int affected, String message) {
        if (affected != 1) {
            throw new IllegalStateException(message);
        }
    }

    private List<ModelRegistryEntryEntity> configSeedEntities() {
        LocalDateTime now = DateTimeUtil.nowUtc();
        return List.of(
                ModelRegistryEntryEntity.builder()
                        .role("baseline")
                        .modelName(blankTo(properties.getBaselineModelName(), "rule-baseline"))
                        .modelVersion(blankTo(properties.getBaselineModelVersion(), "rule-baseline-2026-08"))
                        .featureVersion(blankTo(properties.getFeatureVersion(), "technical-1m"))
                        .trainingWindow(blankTo(properties.getBaselineTrainingWindow(), "deterministic-rule-spec"))
                        .artifactUri(blankTo(properties.getBaselineArtifactUri(), "rules://deterministic-signal-score"))
                        .artifactSha256(blankTo(properties.getBaselineArtifactSha256(),
                                "c6bebea94fb82254ccfc6519877f04d42f3c093f5a638472c23445da24aff4b1"))
                        .trainingDataset(blankTo(properties.getBaselineTrainingDataset(),
                                "rules://deterministic-signal-score"))
                        .metricsJson("{}")
                        .status("ACTIVE")
                        .registeredBy("system")
                        .promotedAt(now)
                        .createdAt(now)
                        .updatedAt(now)
                        .build(),
                ModelRegistryEntryEntity.builder()
                        .role("canary")
                        .modelName(blankTo(properties.getCanaryModelName(), "linear-candidate"))
                        .modelVersion(blankTo(properties.getCanaryModelVersion(), "linear-candidate-2026-08"))
                        .featureVersion(blankTo(properties.getFeatureVersion(), "technical-1m"))
                        .trainingWindow(blankTo(properties.getCanaryTrainingWindow(), "candidate-training-not-scheduled"))
                        .artifactUri(blankTo(properties.getCanaryArtifactUri(), "worker://training/linear-candidate"))
                        .artifactSha256(blankTo(properties.getCanaryArtifactSha256(),
                                "0000000000000000000000000000000000000000000000000000000000000000"))
                        .trainingDataset(blankTo(properties.getCanaryTrainingDataset(),
                                "training-dataset-unavailable"))
                        .metricsJson("{}")
                        .status("REGISTERED")
                        .registeredBy("system")
                        .promotedAt(null)
                        .createdAt(now)
                        .updatedAt(now)
                        .build()
        );
    }

    private void persistAudit(ModelRegistryEntryEntity entry, String changeType, String reason) {
        persistAudit(entry, changeType, reason, "system");
    }

    private void persistAudit(ModelRegistryEntryEntity entry, String changeType, String reason, String operator) {
        if (registryAuditMapper == null) {
            throw new BusinessException(BizCode.SERVICE_UNAVAILABLE, "模型注册服务暂不可用");
        }
        if (entry == null) {
            throw new IllegalArgumentException("model registry audit entry is required");
        }
        int affected = registryAuditMapper.insert(ModelRegistryAudit.builder()
                .modelRegistryId(entry.getId())
                .modelName(entry.getModelName())
                .modelVersion(entry.getModelVersion())
                .changeType(changeType)
                .status(entry.getStatus())
                .artifactUri(entry.getArtifactUri())
                .artifactSha256(entry.getArtifactSha256())
                .reason(reason)
                .operator(blankTo(operator, "system"))
                .createdAt(DateTimeUtil.nowUtc())
                .build());
        if (affected != 1) {
            throw new IllegalStateException("model registry audit could not be persisted");
        }
    }

    private boolean sameRegistration(ModelRegistryEntryEntity existing, ModelRegistryRegistration registration) {
        return same(existing.getRole(), registration.role())
                && same(existing.getModelName(), registration.modelName())
                && same(existing.getModelVersion(), registration.modelVersion())
                && same(existing.getFeatureVersion(), registration.featureVersion())
                && same(existing.getTrainingWindow(), registration.trainingWindow())
                && same(existing.getArtifactUri(), registration.artifactUri())
                && same(existing.getArtifactSha256(), registration.artifactSha256())
                && same(existing.getTrainingDataset(), registration.trainingDataset())
                && same(existing.getMetricsJson(), registration.metricsJson())
                && same(normalizeStatus(existing.getStatus()), registration.status());
    }

    private ModelRegistryEntryEntity findPhysicalEntry(String modelName) {
        if (registryEntryMapper == null || isBlank(modelName)) {
            return null;
        }
        try {
            return registryEntryMapper.selectOne(
                    new QueryWrapper<ModelRegistryEntryEntity>()
                            .eq("model_name", modelName.trim())
                            .eq("status", "ACTIVE")
                            .orderByDesc("promoted_at")
                            .orderByDesc("updated_at")
                            .last("LIMIT 1"));
        } catch (Exception ex) {
            log.warn("Find physical model registry entry failed: {}", ex.getMessage());
            return null;
        }
    }

    private List<PhysicalModelRegistryEntry> configPhysicalEntries() {
        return configSeedEntities().stream()
                .map(this::toPhysicalEntry)
                .toList();
    }

    private PhysicalModelRegistryEntry toPhysicalEntry(ModelRegistryEntryEntity entry) {
        return new PhysicalModelRegistryEntry(
                entry.getRole(),
                entry.getModelName(),
                entry.getModelVersion(),
                entry.getFeatureVersion(),
                entry.getTrainingWindow(),
                entry.getArtifactUri(),
                entry.getArtifactSha256(),
                entry.getTrainingDataset(),
                entry.getMetricsJson(),
                entry.getStatus(),
                entry.getRegisteredBy(),
                entry.getPromotedAt(),
                entry.getCreatedAt(),
                entry.getUpdatedAt());
    }

    private List<ModelRegistryAuditRecord> recentAudits(int limit) {
        if (registryAuditMapper == null) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? 20 : limit, 100));
        try {
            List<ModelRegistryAudit> rows = registryAuditMapper.selectList(
                    new QueryWrapper<ModelRegistryAudit>()
                            .orderByDesc("created_at")
                            .last("LIMIT " + safeLimit));
            if (rows == null) {
                return List.of();
            }
            return rows.stream()
                    .map(row -> new ModelRegistryAuditRecord(
                            row.getModelName(),
                            row.getModelVersion(),
                            row.getChangeType(),
                            row.getStatus(),
                            row.getArtifactUri(),
                            row.getArtifactSha256(),
                            row.getReason(),
                            row.getOperator(),
                            row.getCreatedAt()))
                    .toList();
        } catch (Exception ex) {
            log.warn("Read model registry audits failed: {}", ex.getMessage());
            return List.of();
        }
    }

    private List<String> physicalReadinessReasons(List<PhysicalModelRegistryEntry> entries) {
        List<String> reasons = new ArrayList<>();
        if (entries == null || entries.isEmpty()) {
            reasons.add("physicalRegistry=empty");
            return reasons;
        }
        boolean hasBaseline = entries.stream().anyMatch(entry -> same(entry.role(), "baseline"));
        boolean hasCanary = entries.stream().anyMatch(entry -> same(entry.role(), "canary"));
        if (!hasBaseline) {
            reasons.add("baseline.entry=missing");
        }
        if (!hasCanary) {
            reasons.add("canary.entry=missing");
        }
        long activeBaselineCount = entries.stream()
                .filter(entry -> same(entry.role(), "baseline") && same(entry.status(), "ACTIVE"))
                .count();
        if (activeBaselineCount != 1) {
            reasons.add("baseline.active.required=" + activeBaselineCount);
        }
        for (PhysicalModelRegistryEntry entry : entries) {
            String role = blankTo(entry.role(), "unknown").toLowerCase(Locale.ROOT);
            if (isBlank(entry.modelName())) reasons.add(role + ".modelName=blank");
            if (isBlank(entry.modelVersion())) reasons.add(role + ".modelVersion=blank");
            if (isBlank(entry.featureVersion())) reasons.add(role + ".featureVersion=blank");
            if (isBlank(entry.trainingWindow())) reasons.add(role + ".trainingWindow=blank");
            if (isBlank(entry.artifactUri())) reasons.add(role + ".artifactUri=blank");
            if (isBlank(entry.artifactSha256())) reasons.add(role + ".artifactSha256=blank");
            if (isBlank(entry.trainingDataset())) reasons.add(role + ".trainingDataset=blank");
            if (!same(entry.status(), "ACTIVE")
                    && !same(entry.status(), "APPROVED")
                    && !same(entry.status(), "REGISTERED")
                    && !same(entry.status(), "TRAINED")
                    && !same(entry.status(), "CANDIDATE")
                    && !same(entry.status(), "RETIRED")) {
                reasons.add(role + ".status.invalid=" + entry.status());
            }
        }
        Map<String, Integer> activeCountByRole = new LinkedHashMap<>();
        for (PhysicalModelRegistryEntry entry : entries) {
            if (same(entry.status(), "ACTIVE")) {
                String role = blankTo(entry.role(), "unknown").toLowerCase(Locale.ROOT);
                activeCountByRole.merge(role, 1, Integer::sum);
            }
        }
        activeCountByRole.forEach((role, count) -> {
            if (count > 1) {
                reasons.add(role + ".active.duplicate=" + count);
            }
        });
        return reasons.stream().distinct().toList();
    }

    private ModelRegistryEntry modelEntry(String role, String modelName, String modelVersion, String trainingWindow) {
        return new ModelRegistryEntry(
                role,
                blankTo(modelName, ""),
                blankTo(modelVersion, ""),
                blankTo(trainingWindow, ""));
    }

    private static boolean same(String left, String right) {
        return left != null && right != null && left.trim().equalsIgnoreCase(right.trim());
    }

    private static boolean sameRegistryEntry(ModelRegistryEntryEntity left, ModelRegistryEntryEntity right) {
        if (left == null || right == null) {
            return false;
        }
        if (left.getId() != null && right.getId() != null) {
            return left.getId().equals(right.getId());
        }
        return same(left.getRole(), right.getRole())
                && same(left.getModelName(), right.getModelName())
                && same(left.getModelVersion(), right.getModelVersion());
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw BusinessException.badRequest(field + " is required");
        }
        return value.trim();
    }

    private record PhysicalRegistryReadResult(
            List<ModelRegistryEntryEntity> rows,
            String failureReason
    ) {}

    public record RegistryReadiness(
            boolean ready,
            String status,
            String featureVersion,
            List<String> featureTimeframes,
            List<ModelRegistryEntry> models,
            List<String> reasons
    ) {}

    public record ModelRegistryEntry(
            String role,
            String modelName,
            String modelVersion,
            String trainingWindow
    ) {}

    public record ModelRegistryRegistration(
            String role,
            String modelName,
            String modelVersion,
            String featureVersion,
            String trainingWindow,
            String artifactUri,
            String artifactSha256,
            String trainingDataset,
            String metricsJson,
            String status,
            String operator,
            String reason
    ) {}

    public record ModelRegistryTransitionRequest(
            String role,
            String modelName,
            String modelVersion,
            String operator,
            String reason
    ) {}

    public record ModelRegistryTransitionResult(
            String action,
            PhysicalModelRegistryEntry target,
            List<PhysicalModelRegistryEntry> retiredEntries,
            String reason,
            String operator,
            LocalDateTime changedAt
    ) {}

    public record PhysicalRegistrySnapshot(
            boolean physicalRegistryEnabled,
            boolean ready,
            String status,
            List<PhysicalModelRegistryEntry> entries,
            List<ModelRegistryAuditRecord> audits,
            List<String> reasons,
            long evaluatedAt
    ) {}

    public record PhysicalModelRegistryEntry(
            String role,
            String modelName,
            String modelVersion,
            String featureVersion,
            String trainingWindow,
            String artifactUri,
            String artifactSha256,
            String trainingDataset,
            String metricsJson,
            String status,
            String registeredBy,
            LocalDateTime promotedAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {}

    public record ModelRegistryAuditRecord(
            String modelName,
            String modelVersion,
            String changeType,
            String status,
            String artifactUri,
            String artifactSha256,
            String reason,
            String operator,
            LocalDateTime createdAt
    ) {}

}
