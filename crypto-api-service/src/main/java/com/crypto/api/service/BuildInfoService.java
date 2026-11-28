package com.crypto.api.service;

import com.crypto.api.port.outbound.BuildIdentityProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Service;

/**
 * 构建信息服务
 * 用于提供代码版本与构建时间等信息，便于回测可复现审计。
 */
@Service
public final class BuildInfoService implements BuildIdentityProvider {

    private final BuildProperties buildProperties;

    public BuildInfoService(ObjectProvider<BuildProperties> provider) {
        this.buildProperties = provider.getIfAvailable();
    }

    @Override
    public String getCodeVersion() {
        String baseVersion = null;
        if (buildProperties != null && buildProperties.getVersion() != null
                && !buildProperties.getVersion().isBlank()) {
            baseVersion = buildProperties.getVersion().trim();
        }
        if (baseVersion == null) {
            baseVersion = firstNonBlank(System.getenv("APP_VERSION"), System.getProperty("app.version"));
        }
        String revision = resolveRevision();
        if (baseVersion != null) {
            if (revision != null && !baseVersion.contains(revision)) {
                return baseVersion + "+" + revision;
            }
            return baseVersion;
        }
        return revision != null ? revision : "unknown";
    }

    private String resolveRevision() {
        String fromBuild = buildProperties == null ? null : buildProperties.get("revision");
        return firstNonBlank(
                fromBuild,
                System.getenv("GIT_COMMIT_SHA"),
                System.getenv("APP_REVISION"),
                System.getProperty("app.revision"));
    }

    private static String firstNonBlank(String... candidates) {
        if (candidates == null) {
            return null;
        }
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()
                    && !"unknown".equalsIgnoreCase(candidate.trim())
                    && !candidate.trim().startsWith("${")) {
                return candidate.trim();
            }
        }
        return null;
    }

    @Override
    public String getBuildTime() {
        if (buildProperties != null && buildProperties.getTime() != null) {
            return buildProperties.getTime().toString();
        }
        String env = System.getenv("BUILD_TIME");
        if (env != null && !env.isBlank()) {
            return env;
        }
        return "unknown";
    }
}
