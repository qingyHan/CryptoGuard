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
public class BuildInfoService implements BuildIdentityProvider {

    private final BuildProperties buildProperties;

    public BuildInfoService(ObjectProvider<BuildProperties> provider) {
        this.buildProperties = provider.getIfAvailable();
    }

    @Override
    public String getCodeVersion() {
        if (buildProperties != null && buildProperties.getVersion() != null) {
            return buildProperties.getVersion();
        }
        String env = System.getenv("APP_VERSION");
        if (env != null && !env.isBlank()) {
            return env;
        }
        String sys = System.getProperty("app.version");
        if (sys != null && !sys.isBlank()) {
            return sys;
        }
        return "unknown";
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
