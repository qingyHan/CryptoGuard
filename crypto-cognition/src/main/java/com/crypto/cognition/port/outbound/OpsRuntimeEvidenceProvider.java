package com.crypto.cognition.port.outbound;

/** 提供运维诊断所需的部署与进程身份事实。 */
@FunctionalInterface
public interface OpsRuntimeEvidenceProvider {

    RuntimeEvidence snapshot(String serviceName);

    record RuntimeEvidence(
            String source,
            String provenance,
            long observedAt,
            String serviceName,
            String codeVersion,
            String buildTime,
            String instanceId,
            String javaVersion,
            String runtimeName,
            long processStartTime,
            long uptimeMs) {
        public RuntimeEvidence(
                String provenance,
                String serviceName,
                String codeVersion,
                String buildTime,
                String instanceId,
                String javaVersion,
                String runtimeName,
                long processStartTime,
                long uptimeMs) {
            this(
                    "java-runtime-mxbean",
                    provenance,
                    System.currentTimeMillis(),
                    serviceName,
                    codeVersion,
                    buildTime,
                    instanceId,
                    javaVersion,
                    runtimeName,
                    processStartTime,
                    uptimeMs);
        }
    }
}
