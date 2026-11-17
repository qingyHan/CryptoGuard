package com.crypto.api.cognition.outbound;

import com.crypto.api.port.outbound.BuildIdentityProvider;
import com.crypto.cognition.port.outbound.OpsRuntimeEvidenceProvider;
import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;

/** 构造已观测的部署与进程证据，不读取本地源码工作区。 */
@Component
public class OpsRuntimeEvidenceAdapter implements OpsRuntimeEvidenceProvider {

    private final BuildIdentityProvider buildIdentityProvider;

    public OpsRuntimeEvidenceAdapter(BuildIdentityProvider buildIdentityProvider) {
        this.buildIdentityProvider = buildIdentityProvider;
    }

    @Override
    public RuntimeEvidence snapshot(String serviceName) {
        var runtime = ManagementFactory.getRuntimeMXBean();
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
                runtime.getUptime());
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
