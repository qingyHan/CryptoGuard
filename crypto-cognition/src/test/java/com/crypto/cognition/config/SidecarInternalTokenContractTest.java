package com.crypto.cognition.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Java → Python sidecar 调用的内部鉴权契约测试。
 * <p>
 * Python sidecar 的 {@code app/security.py} 对 {@code /api/cognition/**} 强制校验
 * {@code X-Internal-Token}。任何在 Java 侧手搓 {@code HttpRequest} 直连 sidecar 却忘记带该头的调用点，
 * 都会被 401 拒绝，然后落进各自的"优雅降级"分支——**不抛异常、不报错**，
 * 表现为"Python 推理不可用"，极难定位。
 * </p>
 * <p>
 * 因此本测试用源码扫描固定：凡是读取 {@code getPythonEngineUrl()} 的类，
 * 必须经由 {@link SidecarRequestFactory} 构造请求（该工厂统一注入令牌）。
 * </p>
 */
@DisplayName("Cognition sidecar — 内部鉴权契约")
class SidecarInternalTokenContractTest {

    private static final Path MAIN_SOURCES =
            Paths.get("src", "main", "java", "com", "crypto", "cognition");

    @Test
    @DisplayName("所有直连 Python sidecar 的类都必须经 SidecarRequestFactory 构造请求")
    void everySidecarCallerUsesTheSharedRequestFactory() throws IOException {
        List<String> offenders = new ArrayList<>();

        try (Stream<Path> paths = Files.walk(MAIN_SOURCES)) {
            List<Path> javaFiles = paths
                    .filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .toList();

            for (Path javaFile : javaFiles) {
                String source = Files.readString(javaFile, StandardCharsets.UTF_8);
                if (!source.contains("getPythonEngineUrl()")) {
                    continue;
                }
                if (javaFile.getFileName().toString().equals("SidecarRequestFactory.java")) {
                    continue;
                }
                if (!source.contains("SidecarRequestFactory")) {
                    offenders.add(MAIN_SOURCES.relativize(javaFile).toString());
                }
            }
        }

        assertThat(offenders)
                .as("这些类直连 Python sidecar 但未经 SidecarRequestFactory，"
                        + "很可能缺少 X-Internal-Token，会被 sidecar 401 后静默降级")
                .isEmpty();
    }

    @Test
    @DisplayName("扫描确实覆盖到了 sidecar 调用点（防止断言因路径写错而空转）")
    void scanActuallyFindsSidecarCallers() throws IOException {
        try (Stream<Path> paths = Files.walk(MAIN_SOURCES)) {
            long callers = paths
                    .filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> {
                        try {
                            return Files.readString(path, StandardCharsets.UTF_8).contains("getPythonEngineUrl()");
                        } catch (IOException e) {
                            throw new IllegalStateException(e);
                        }
                    })
                    .count();

            assertThat(callers)
                    .as("应至少扫描到 Why / CEP / MonthlyReview 三个 sidecar 调用点")
                    .isGreaterThanOrEqualTo(3);
        }
    }
}
