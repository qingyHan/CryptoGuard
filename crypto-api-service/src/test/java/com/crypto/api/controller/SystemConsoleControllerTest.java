package com.crypto.api.controller;

import com.crypto.api.service.FlinkMonitorService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SystemConsoleControllerTest {
    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "file:///etc/passwd", "//example.com", "https://user:secret@example.com",
            "https://example.com/?token=secret", "https://example.com/#secret", "http://example.com:65536", "http://example.com:0", "http://bad host"})
    void rejectsUnsafeConsoleLinks(String value) {
        assertThat(SystemConsoleController.safeUrl(value)).isNull();
    }

    @Test void preservesDeploymentAddressWithoutInventingHealth() {
        FlinkMonitorService monitor = mock(FlinkMonitorService.class);
        when(monitor.getJobStats()).thenReturn(Map.of("status", "RUNNING", "lastCheckpointTime", 123));
        var response = new SystemConsoleController(monitor, "https://ops.example.com/flink/", "http://localhost:3001", "").read();
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var entries = response.getBody();
        assertThat(entries).hasSize(3);
        assertThat(entries.get(0).consoleUrl()).isEqualTo("https://ops.example.com/flink/");
        assertThat(entries.get(0).checkScope()).isEqualTo("REQUIRED_FLINK_JOBS");
        assertThat(entries.get(0).checkedAt()).isGreaterThan(123L);
        assertThat(entries.get(1).status()).isEqualTo("UNKNOWN");
        assertThat(entries.get(1).checkedAt()).isNull();
        assertThat(entries.get(2).linkState()).isEqualTo("NOT_CONFIGURED");
        verify(monitor).getJobStats();
    }

    @Test void failedProbeKeepsOtherEntriesWithoutExposingException() {
        FlinkMonitorService monitor = mock(FlinkMonitorService.class);
        when(monitor.getJobStats()).thenThrow(new IllegalStateException("private-secret"));
        var entries = new SystemConsoleController(monitor, "http://user:secret@internal", "", "").read().getBody();
        assertThat(entries).hasSize(3);
        assertThat(entries.get(0).status()).isEqualTo("UNKNOWN");
        assertThat(entries.get(0).reason()).isEqualTo("CHECK_FAILED");
        assertThat(entries.get(0).linkState()).isEqualTo("INVALID_CONFIGURATION");
        assertThat(entries.toString()).doesNotContain("secret", "internal");
    }
}
