package com.crypto.collector.config;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DockerComposeDepthEnvContractTest {

    @Test
    void collectorServicePassesDepthRuntimeEnvironment() throws Exception {
        String compose = Files.readString(Path.of("..", "docker-compose.yml"));
        String collectorBlock = serviceBlock(compose, "crypto-collector:");

        assertThat(collectorBlock)
                .contains(
                        "COLLECTOR_DEPTH_ENABLED:",
                        "COLLECTOR_DEPTH_BINANCE_WS_BASE_URL:",
                        "COLLECTOR_DEPTH_SYMBOLS:",
                        "COLLECTOR_DEPTH_LEVELS:",
                        "COLLECTOR_DEPTH_UPDATE_SPEED_MS:",
                        "COLLECTOR_DEPTH_PUBLISH_KAFKA:",
                        "COLLECTOR_DEPTH_SNAPSHOT_TTL_SECONDS:");
    }

    private static String serviceBlock(String compose, String serviceName) {
        List<String> lines = compose.lines().toList();
        int start = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).equals("  " + serviceName)) {
                start = i;
                break;
            }
        }
        assertThat(start).as("service %s exists", serviceName).isGreaterThanOrEqualTo(0);

        StringBuilder block = new StringBuilder();
        block.append(lines.get(start)).append('\n');
        for (int i = start + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith("  ") && !line.startsWith("    ") && !line.isBlank()) {
                break;
            }
            block.append(line).append('\n');
        }
        return block.toString();
    }
}
