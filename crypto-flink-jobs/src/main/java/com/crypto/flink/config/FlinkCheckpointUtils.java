package com.crypto.flink.config;

import org.apache.flink.configuration.CheckpointingOptions;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.configuration.StateBackendOptions;
import org.apache.flink.core.execution.CheckpointingMode;
import org.apache.flink.util.ParameterTool;
import org.apache.flink.streaming.api.environment.CheckpointConfig;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Flink Checkpoint 统一配置工具
 * <p>
 * 为所有 Flink 作业提供一致的、生产级的 Checkpoint 配置。
 * 支持通过 ParameterTool 参数覆盖默认值。
 * </p>
 *
 * <h3>参数列表</h3>
 * <ul>
 *   <li>{@code checkpoint.interval} — 检查点间隔（ms），默认 120000</li>
 *   <li>{@code checkpoint.timeout} — 检查点超时（ms），默认 120000</li>
 *   <li>{@code checkpoint.min-pause} — 两次检查点最小间隔（ms），默认 60000</li>
 *   <li>{@code checkpoint.max-concurrent} — 最大并发检查点数，默认 1</li>
 *   <li>{@code state.checkpoints.dir} — checkpoint 存储目录，默认 file:///opt/flink/checkpoints</li>
 *   <li>{@code state.savepoints.dir} — savepoint 存储目录，默认 file:///opt/flink/savepoints</li>
 * </ul>
 */
public final class FlinkCheckpointUtils {

    private static final Logger log = LoggerFactory.getLogger(FlinkCheckpointUtils.class);

    private static final long DEFAULT_INTERVAL_MS = 120_000L;
    private static final long DEFAULT_TIMEOUT_MS = 120_000L;
    private static final long DEFAULT_MIN_PAUSE_MS = 60_000L;
    private static final int DEFAULT_MAX_CONCURRENT = 1;

    private FlinkCheckpointUtils() {
        // utility class
    }

    /**
     * 为 StreamExecutionEnvironment 配置生产级 Checkpoint 策略
     *
     * @param env    Flink 执行环境
     * @param params 参数工具（可覆盖默认值）
     */
    public static void configure(StreamExecutionEnvironment env, ParameterTool params) {
        long intervalMs = params.getLong("checkpoint.interval", DEFAULT_INTERVAL_MS);
        long timeoutMs = params.getLong("checkpoint.timeout", DEFAULT_TIMEOUT_MS);
        long minPauseMs = params.getLong("checkpoint.min-pause", DEFAULT_MIN_PAUSE_MS);
        int maxConcurrent = params.getInt("checkpoint.max-concurrent", DEFAULT_MAX_CONCURRENT);
        if (intervalMs <= 0L || timeoutMs <= 0L || minPauseMs < 0L || maxConcurrent <= 0) {
            throw new IllegalArgumentException(
                    "checkpoint.interval/timeout must be positive, checkpoint.min-pause must be non-negative, "
                            + "checkpoint.max-concurrent must be positive");
        }

        // 启用 Checkpoint 并指定 EXACTLY_ONCE 语义
        env.enableCheckpointing(intervalMs);

        CheckpointConfig config = env.getCheckpointConfig();
        config.setCheckpointingConsistencyMode(CheckpointingMode.EXACTLY_ONCE);
        config.setCheckpointTimeout(timeoutMs);
        config.setMinPauseBetweenCheckpoints(minPauseMs);
        config.setMaxConcurrentCheckpoints(maxConcurrent);

        // 保留 Checkpoint 在作业取消时不删除，支持手动恢复
        config.setExternalizedCheckpointRetention(
                org.apache.flink.configuration.ExternalizedCheckpointRetention.RETAIN_ON_CANCELLATION);

        // ── Explicit StateBackend + CheckpointStorage ───────────────────────────────
        // 个人主机/WSL 环境下默认使用 hashmap 后端（状态规模小，无需 RocksDB 的磁盘 IO 开销）
        // 生产环境可通过 --state.backend rocksdb 或 FLINK_PROPERTIES 覆盖
        String stateBackend = params.get("state.backend",
                System.getProperty("state.backend", "hashmap"));
        String checkpointsDir = params.get("state.checkpoints.dir",
                System.getProperty("state.checkpoints.dir", "file:///opt/flink/checkpoints"));
        String savepointsDir = params.get("state.savepoints.dir",
                System.getProperty("state.savepoints.dir", "file:///opt/flink/savepoints"));

        Configuration flinkConf = new Configuration();
        flinkConf.set(StateBackendOptions.STATE_BACKEND, stateBackend);
        flinkConf.set(CheckpointingOptions.CHECKPOINTS_DIRECTORY, checkpointsDir);
        flinkConf.set(CheckpointingOptions.SAVEPOINT_DIRECTORY, savepointsDir);
        // Incremental checkpoints reduce checkpoint size significantly — only for RocksDB
        boolean useIncremental = "rocksdb".equalsIgnoreCase(stateBackend);
        flinkConf.set(CheckpointingOptions.INCREMENTAL_CHECKPOINTS, useIncremental);
        env.configure(flinkConf);

        log.info("Checkpoint configured: mode=EXACTLY_ONCE, interval={}ms, timeout={}ms, minPause={}ms, "
                        + "maxConcurrent={}, retention=RETAIN_ON_CANCELLATION, stateBackend={}, checkpointsDir={}",
                intervalMs, timeoutMs, minPauseMs, maxConcurrent, stateBackend, checkpointsDir);
    }

    /**
     * 根据字符串模式解析 Kafka 消费起始位移策略。
     *
     * <ul>
     *   <li>{@code "earliest"} — 从最早可用偏移量消费</li>
     *   <li>{@code "latest"} — 从最新偏移量消费</li>
     * </ul>
     *
     * <p>原来各 Flink Job 中各自维护了逐字相同的私有方法，提取至此统一管理，
     * 修改偏移量策略时只需改一处。</p>
     *
     * @param mode 偏移量模式字符串，通常来自 {@code params.get("kafka.starting.offsets", "latest")}
     * @return 对应的 {@link org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer}
     */
    public static org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer
            resolveOffsetsInitializer(String mode) {
        if (mode == null || mode.isBlank() || "latest".equalsIgnoreCase(mode)) {
            return org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer.latest();
        }
        if ("earliest".equalsIgnoreCase(mode)) {
            return org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer.earliest();
        }
        throw new IllegalArgumentException("kafka.starting.offsets must be either earliest or latest");
    }
}
