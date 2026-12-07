package com.crypto.api.cognition.outbound;

import com.crypto.api.port.outbound.BuildIdentityProvider;
import com.crypto.cognition.port.outbound.OpsRuntimeEvidenceProvider;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import lombok.extern.slf4j.Slf4j;

import java.lang.management.ManagementFactory;

/** 构造已观测的部署与进程证据，不读取本地源码工作区。 */
@Slf4j
@Component
public final class OpsRuntimeEvidenceAdapter implements OpsRuntimeEvidenceProvider {

    private final BuildIdentityProvider buildIdentityProvider;

    private final String serviceName;

    public OpsRuntimeEvidenceAdapter(BuildIdentityProvider buildIdentityProvider,
            @Value("${spring.application.name}") String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("spring.application.name must identify the observed service");
        }
        this.buildIdentityProvider = buildIdentityProvider;
        this.serviceName = serviceName;
    }

    @Override
    public RuntimeEvidence snapshot() {
        var runtime = ManagementFactory.getRuntimeMXBean();
        Double cpu = null;
        Double physicalMemory = null;
        Double heap = null;
        try {
            var os = ManagementFactory.getOperatingSystemMXBean();
            if (os instanceof com.sun.management.OperatingSystemMXBean extended) {
                cpu = percentage(extended.getCpuLoad() * 100.0);
                long total = extended.getTotalMemorySize();
                long free = extended.getFreeMemorySize();
                if (total > 0) physicalMemory = percentage((total - free) * 100.0 / total);
            }
            var memory = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
            long limit = memory.getMax() > 0 ? memory.getMax() : memory.getCommitted();
            if (limit > 0) heap = percentage(memory.getUsed() * 100.0 / limit);
        } catch (RuntimeException failure) {
            log.warn("Ops 进程指标采集不完整: failureType={}", failure.getClass().getSimpleName());
        }
        return new RuntimeEvidence(
                "java-runtime-mxbean",
                "OBSERVED",
                System.currentTimeMillis(),
                serviceName,
                buildIdentityProvider.getCodeVersion(),
                buildIdentityProvider.getBuildTime(),
                resolveInstanceId(runtime.getName()),
                System.getProperty("java.version", "unknown"),
                runtime.getName(),
                runtime.getStartTime(),
                runtime.getUptime(), cpu, physicalMemory, heap);
    }

    static Double percentage(double value) {
        return Double.isFinite(value) && value >= 0.0 && value <= 100.0 ? value : null;
    }

    private String resolveInstanceId(String runtimeName) {
        String configured = System.getProperty("instance.id");
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        String hostname = System.getenv("HOSTNAME");
        if (hostname != null && !hostname.isBlank()) {
            return hostname.trim();
        }
        return runtimeName == null || runtimeName.isBlank() ? "unknown" : runtimeName;
    }
}
