package com.crypto.collector.service;

import com.crypto.collector.config.LakehouseProperties;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 本地恢复日志写入器。
 *
 * <p>恢复路径只在主归档或 Kafka 发送失败时使用。方法返回成功即表示记录已经强制
 * 刷入本地文件；若文件系统不可写则向调用方抛出异常，禁止用内存入队冒充持久化。</p>
 */
final class LakehouseDlqWriter {

    private static final ConcurrentHashMap<Path, Object> FILE_LOCKS = new ConcurrentHashMap<>();

    private LakehouseDlqWriter() {
    }

    /** 同步持久化恢复记录；只有数据完成强制落盘后才返回成功。 */
    static void append(LakehouseProperties properties, String format, String reason,
            Long eventTimeMs, Object payload) throws Exception {
        RecoveryRecord record = snapshot(properties, format, reason, eventTimeMs, payload);
        writeRecord(record, true);
    }

    /**
     * 同步持久化关键恢复记录。
     *
     * <p>仅用于 Kafka 主通道确认失败等低频故障路径；返回前记录已写入本地文件，
     * 为后续发送 Kafka DLQ 提供独立于 broker 的持久化屏障。</p>
     */
    static void appendDurable(LakehouseProperties properties, String format, String reason,
            Long eventTimeMs, Object payload) throws Exception {
        append(properties, format, reason, eventTimeMs, payload);
    }

    private static RecoveryRecord snapshot(LakehouseProperties properties, String format, String reason,
            Long eventTimeMs, Object payload) {
        if (payload == null) {
            throw new IllegalArgumentException("Lakehouse recovery payload must not be null");
        }
        LocalDateTime eventTime = eventTimeMs == null || eventTimeMs <= 0L
                ? DateTimeUtil.nowUtc() : DateTimeUtil.timestampToUtcDateTime(eventTimeMs);
        Path path = Path.of(properties.getDlqPath(),
                "date=" + eventTime.toLocalDate(),
                "hour=" + String.format("%02d", eventTime.getHour()),
                format + "-recovery.jsonl").toAbsolutePath().normalize();
        // 先生成不可变快照，避免后台线程看到调用方随后修改的 TradeEvent。
        String payloadJson = JsonUtil.toJson(payload);
        if (payloadJson == null || payloadJson.isBlank()) {
            throw new IllegalArgumentException("Lakehouse recovery payload cannot be serialized");
        }
        return new RecoveryRecord(path, format, reason, DateTimeUtil.nowUtc().toString(), payloadJson);
    }

    private static void writeRecord(RecoveryRecord record, boolean forceToDisk) throws Exception {
        Object lock = FILE_LOCKS.computeIfAbsent(record.path(), ignored -> new Object());
        synchronized (lock) {
            Path parent = record.path().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            // 直接拼接已经序列化的 payload，避免先反序列化为 Double 造成 BigDecimal 精度损失。
            String line = "{\"format\":" + JsonUtil.toJson(record.format())
                    + ",\"reason\":" + JsonUtil.toJson(record.reason())
                    + ",\"recordedAt\":" + JsonUtil.toJson(record.recordedAt())
                    + ",\"payload\":" + record.payloadJson()
                    + "}" + System.lineSeparator();
            try (FileChannel channel = FileChannel.open(record.path(),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ByteBuffer buffer = StandardCharsets.UTF_8.encode(line);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                if (forceToDisk) {
                    channel.force(true);
                }
            }
        }
    }

    /** 同步实现没有后台 writer，保留该方法以维持归档服务的统一关闭合同。 */
    static void close(LakehouseProperties properties, String format, long timeoutMs) {
        // 无后台资源需要关闭。
    }

    private record RecoveryRecord(Path path, String format, String reason,
                                  String recordedAt, String payloadJson) {
    }
}
