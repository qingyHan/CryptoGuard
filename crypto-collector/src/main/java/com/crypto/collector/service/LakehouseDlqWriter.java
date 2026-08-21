package com.crypto.collector.service;

import com.crypto.collector.config.LakehouseProperties;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/** 本地归档的同步恢复队列；仅在内存队列拒绝或最终 flush 失败时使用。 */
final class LakehouseDlqWriter {

    private static final Object WRITE_MONITOR = new Object();

    private LakehouseDlqWriter() {
    }

    static void append(LakehouseProperties properties, String format, String reason,
            Long eventTimeMs, Object payload) throws Exception {
        LocalDateTime eventTime = eventTimeMs == null || eventTimeMs <= 0L
                ? DateTimeUtil.nowUtc() : DateTimeUtil.timestampToUtcDateTime(eventTimeMs);
        Path path = Path.of(properties.getDlqPath(),
                "date=" + eventTime.toLocalDate(),
                "hour=" + String.format("%02d", eventTime.getHour()),
                format + "-recovery.jsonl");
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("format", format);
        envelope.put("reason", reason);
        envelope.put("recordedAt", DateTimeUtil.nowUtc().toString());
        envelope.put("payload", payload);
        String line = JsonUtil.toJson(envelope) + System.lineSeparator();

        synchronized (WRITE_MONITOR) {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(path, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }
}
