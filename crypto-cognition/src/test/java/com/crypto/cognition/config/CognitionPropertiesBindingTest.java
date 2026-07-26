package com.crypto.cognition.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link CognitionProperties} 配置绑定测试。
 * <p>
 * 重点固定 {@code cognition.py.internal-token} 的绑定链路：容器环境经
 * {@code COGNITION_PY_INTERNAL_TOKEN} 注入，Java 侧必须真的绑上，
 * 否则 {@code WhyEngineService} 代理到 Python sidecar 的请求会缺少 {@code X-Internal-Token}，
 * 被 401 拒绝后静默降级成模板叙事——这类失败不会抛异常，只能靠契约测试拦住。
 * </p>
 */
@DisplayName("CognitionProperties — 配置绑定契约")
class CognitionPropertiesBindingTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of())
            .withUserConfiguration(TestConfig.class);

    @org.springframework.boot.context.properties.EnableConfigurationProperties(CognitionProperties.class)
    static class TestConfig {
    }

    @Test
    @DisplayName("cognition.py.internal-token 能绑定到 py.internalToken")
    void bindsInternalTokenFromCanonicalProperty() {
        contextRunner
                .withPropertyValues("cognition.py.internal-token=bound-token")
                .run(context -> assertThat(context.getBean(CognitionProperties.class).getPy().getInternalToken())
                        .isEqualTo("bound-token"));
    }

    @Test
    @DisplayName("未设置时 internalToken 为空串，代表本地无鉴权部署")
    void defaultsToEmptyToken() {
        contextRunner.run(context ->
                assertThat(context.getBean(CognitionProperties.class).getPy().getInternalToken()).isEmpty());
    }

    @Test
    @DisplayName("cognition.py 下的其他属性（CognitionPyClient 用 @Value 读取）不会导致绑定失败")
    void toleratesSiblingPyPropertiesOwnedByPyClient() {
        contextRunner
                .withPropertyValues(
                        "cognition.py.internal-token=bound-token",
                        "cognition.py.base-url=http://localhost:8090",
                        "cognition.py.enabled=true",
                        "cognition.py.timeout-ms=60000")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(CognitionProperties.class).getPy().getInternalToken())
                            .isEqualTo("bound-token");
                });
    }
}
