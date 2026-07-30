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

/** Java 认知模块只能通过出站端口访问 Python Sidecar。 */
@DisplayName("Cognition Sidecar 出站端口契约")
class SidecarGatewayContractTest {

    private static final Path MAIN_SOURCES =
            Paths.get("src", "main", "java", "com", "crypto", "cognition");

    @Test
    @DisplayName("认知领域与应用服务不得拥有 HTTP 传输实现")
    void cognitionSourcesMustDependOnGatewayInsteadOfHttpTransport() throws IOException {
        List<String> offenders = new ArrayList<>();

        for (Path javaFile : javaSources()) {
            String source = Files.readString(javaFile, StandardCharsets.UTF_8);
            if (source.contains("java.net.http.HttpClient")
                    || source.contains("java.net.http.HttpRequest")
                    || source.contains("getPythonEngineUrl()")) {
                offenders.add(MAIN_SOURCES.relativize(javaFile).toString());
            }
        }

        assertThat(offenders)
                .as("认知模块不得绕过 CognitionSidecarGateway 自行实现 HTTP")
                .isEmpty();
    }

    @Test
    @DisplayName("扫描确实覆盖主要 Sidecar 消费者")
    void scanActuallyFindsGatewayConsumers() throws IOException {
        long callers = 0;
        for (Path javaFile : javaSources()) {
            String source = Files.readString(javaFile, StandardCharsets.UTF_8);
            if (!javaFile.getFileName().toString().equals("CognitionSidecarGateway.java")
                    && source.contains("CognitionSidecarGateway")) {
                callers++;
            }
        }

        assertThat(callers)
                .as("应覆盖 Why、CEP、报告和运维诊断等 Sidecar 消费者")
                .isGreaterThanOrEqualTo(5);
    }

    private static List<Path> javaSources() throws IOException {
        try (Stream<Path> paths = Files.walk(MAIN_SOURCES)) {
            return paths
                    .filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .toList();
        }
    }
}
