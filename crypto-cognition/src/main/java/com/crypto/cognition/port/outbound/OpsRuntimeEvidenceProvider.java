package com.crypto.cognition.port.outbound;

import com.fasterxml.jackson.annotation.JsonProperty;

/** 提供被观察进程的身份和指标；调用方不能指定其服务归属。 */
@FunctionalInterface
public interface OpsRuntimeEvidenceProvider {
    String SCHEMA_VERSION = "ops-runtime-evidence-v2";

    RuntimeEvidence snapshot();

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
            long uptimeMs,
            Double cpuUsage,
            Double physicalMemoryUsage,
            Double jvmHeapUsage) {
        @JsonProperty("schemaVersion")
        public String schemaVersion() {
            return SCHEMA_VERSION;
        }
    }
}
