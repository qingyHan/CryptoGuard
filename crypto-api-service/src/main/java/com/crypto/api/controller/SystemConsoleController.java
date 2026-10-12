package com.crypto.api.controller;

import com.crypto.api.service.FlinkMonitorService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 运维控制台目录；外部链接只用于浏览器跳转，绝不作为服务端探测地址。 */
@RestController
@RequestMapping("/api/admin/system/consoles")
@PreAuthorize("hasAnyRole('ADMIN', 'OPS')")
public class SystemConsoleController {
    private final FlinkMonitorService flink;
    private final String flinkUrl;
    private final String grafanaUrl;
    private final String prometheusUrl;

    public SystemConsoleController(FlinkMonitorService flink,
            @Value("${SYSTEM_CONSOLE_FLINK_URL:}") String flinkUrl,
            @Value("${SYSTEM_CONSOLE_GRAFANA_URL:}") String grafanaUrl,
            @Value("${SYSTEM_CONSOLE_PROMETHEUS_URL:}") String prometheusUrl) {
        this.flink = flink;
        this.flinkUrl = flinkUrl;
        this.grafanaUrl = grafanaUrl;
        this.prometheusUrl = prometheusUrl;
    }

    @GetMapping
    public ResponseEntity<List<ConsoleEntry>> read() {
        String status = "UNKNOWN";
        String reason = "CHECK_FAILED";
        try {
            Map<String, Object> stats = flink.getJobStats();
            Object value = stats == null ? null : stats.get("status");
            if (value instanceof String state && Set.of("RUNNING", "STARTING", "FAILED", "STOPPED",
                    "DEGRADED", "DISCONNECTED", "ERROR").contains(state)) {
                status = state;
                reason = "RUNNING".equals(state) ? "REQUIRED_JOBS_RUNNING" : "JOBS_NOT_CONFIRMED_RUNNING";
            }
        } catch (RuntimeException ignored) {
            // 只返回稳定失败原因，不泄漏内部地址或异常正文；其他目录项仍可读取。
        }
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(List.of(
                entry("flink", "Flink Web UI", flinkUrl, status, "REQUIRED_FLINK_JOBS",
                        System.currentTimeMillis(), reason),
                entry("grafana", "Grafana", grafanaUrl, "UNKNOWN", "NOT_CHECKED", null, "NO_PROBE"),
                entry("prometheus", "Prometheus", prometheusUrl, "UNKNOWN", "NOT_CHECKED", null, "NO_PROBE")));
    }

    private static ConsoleEntry entry(String id, String name, String configuredUrl, String status,
            String scope, Long checkedAt, String reason) {
        String url = safeUrl(configuredUrl);
        String linkState = configuredUrl == null || configuredUrl.isBlank() ? "NOT_CONFIGURED"
                : url == null ? "INVALID_CONFIGURATION" : "CONFIGURED";
        return new ConsoleEntry(id, name, status, scope, checkedAt, reason, url, linkState,
                List.of("ROLE_ADMIN", "ROLE_OPS"));
    }

    static String safeUrl(String value) {
        if (value == null || value.isBlank() || value.length() > 2048) return null;
        try {
            URI uri = URI.create(value.trim());
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getPort() > 65535 || uri.getPort() == 0) return null;
            return uri.toASCIIString();
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public record ConsoleEntry(String id, String name, String status, String checkScope,
            Long checkedAt, String reason, String consoleUrl, String linkState, List<String> accessRoles) {}
}
