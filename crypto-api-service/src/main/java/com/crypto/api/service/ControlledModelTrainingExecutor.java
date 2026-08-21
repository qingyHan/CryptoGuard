package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 固定训练入口的无 shell 执行器。
 */
@Component
public class ControlledModelTrainingExecutor {

    private final ModelProperties properties;

    public ControlledModelTrainingExecutor(ModelProperties properties) {
        this.properties = properties;
    }

    @FunctionalInterface
    public interface LeaseCheck {
        void assertUsable();
    }

    public ExecutionResult execute(Path repositoryRoot, Path outputDirectory, List<String> arguments,
            long lifecycleDeadlineNanos, LeaseCheck leaseCheck) {
        if (leaseCheck == null) {
            throw new IllegalArgumentException("training lease check is required");
        }
        long leaseDurationMs = properties.getTraining().getLeaseDurationMs();
        if (lifecycleDeadlineNanos <= System.nanoTime()) {
            throw new ModelTrainingGovernanceService.TrainingLifecycleTimeoutException(
                    "controlled training full lifecycle deadline expired");
        }
        leaseCheck.assertUsable();
        Path normalizedRoot = repositoryRoot.toAbsolutePath().normalize();
        Path script = normalizedRoot.resolve("tools/model/train_signal_model.py").normalize();
        if (!script.startsWith(normalizedRoot) || !Files.isRegularFile(script)) {
            throw new IllegalStateException("controlled training entry point is unavailable");
        }
        Path normalizedOutput = outputDirectory.toAbsolutePath().normalize();
        if (!normalizedOutput.startsWith(normalizedRoot)) {
            throw new IllegalArgumentException("training output directory escapes repository root");
        }
        List<String> command = new ArrayList<>();
        command.add(properties.getTraining().getPythonExecutable());
        command.add(script.toString());
        command.addAll(arguments);
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(normalizedRoot.toFile());
        builder.redirectErrorStream(true);
        Path logPath = normalizedOutput.resolve("training.log").normalize();
        if (!logPath.startsWith(normalizedOutput)) {
            throw new IllegalArgumentException("training log path escapes controlled output directory");
        }
        try {
            Files.createDirectories(normalizedOutput);
            leaseCheck.assertUsable();
        } catch (IOException ex) {
            throw new IllegalStateException("controlled training output directory could not be created", ex);
        }
        Map<String, String> environment = builder.environment();
        // 不接受请求提供的环境变量；仅保留部署层显式注入的 ClickHouse 连接配置。
        environment.remove("MODEL_TRAIN_NAME");
        environment.remove("MODEL_TRAIN_VERSION");
        environment.remove("MODEL_TRAIN_ROLE");
        environment.remove("MODEL_TRAIN_REGISTERED_BY");
        environment.remove("MODEL_TRAIN_SYMBOLS");
        environment.remove("MODEL_TRAIN_TIMEFRAME");
        Process process = null;
        Thread logPump = null;
        try {
            process = builder.start();
            Process startedProcess = process;
            logPump = Thread.ofVirtual().name("model-training-log-pump").start(
                    () -> copyBounded(startedProcess.getInputStream(), logPath,
                            properties.getTraining().getMaxOutputBytes()));
            long checkIntervalMs = Math.max(1_000L, leaseDurationMs / 3L);
            while (true) {
                long remainingNanos = lifecycleDeadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    terminateProcessTree(process);
                    joinLogPump(logPump);
                    return executionFailure(logPath, true);
                }
                long waitMs = Math.max(1L, Math.min(checkIntervalMs,
                        TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
                if (process.waitFor(waitMs, TimeUnit.MILLISECONDS)) {
                    joinLogPump(logPump);
                    return new ExecutionResult(process.exitValue() == 0, process.exitValue(), false,
                            readBoundedBestEffort(logPath));
                }
                try {
                    leaseCheck.assertUsable();
                } catch (RuntimeException ex) {
                    terminateProcessTree(process);
                    joinLogPump(logPump);
                    throw ex;
                }
            }
        } catch (InterruptedException ex) {
            if (process != null) {
                terminateProcessTree(process);
            }
            if (logPump != null) {
                logPump.interrupt();
            }
            Thread.currentThread().interrupt();
            throw new IllegalStateException("controlled training execution interrupted", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("controlled training execution could not start", ex);
        }
    }

    private void joinLogPump(Thread logPump) throws InterruptedException {
        if (logPump != null) {
            logPump.join(TimeUnit.SECONDS.toMillis(5));
        }
    }

    private void copyBounded(java.io.InputStream input, Path logPath, int configuredMaximum) {
        long maximum = Math.max(1024, configuredMaximum);
        try (input; java.io.OutputStream output = Files.newOutputStream(logPath)) {
            byte[] buffer = new byte[4096];
            long written = 0;
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (written < maximum) {
                    int accepted = (int) Math.min(read, maximum - written);
                    output.write(buffer, 0, accepted);
                    written += accepted;
                }
            }
        } catch (IOException ex) {
            // 进程终态与租约状态仍是权威；有界日志仅用于诊断。
        }
    }

    private ExecutionResult executionFailure(Path logPath, boolean timedOut) {
        return new ExecutionResult(false, -1, timedOut, readBoundedBestEffort(logPath));
    }

    private void terminateProcessTree(Process process) {
        ProcessHandle root = process.toHandle();
        Set<ProcessHandle> observed = new LinkedHashSet<>();
        long descendantDeadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
        while (root.isAlive() && System.nanoTime() < descendantDeadline) {
            List<ProcessHandle> descendants = root.descendants()
                    .sorted(Comparator.comparingInt(this::processDepth).reversed())
                    .toList();
            observed.addAll(descendants);
            descendants.forEach(this::destroyForciblyIfAlive);
            try {
                Thread.sleep(25L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        destroyForciblyIfAlive(root);
        long deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos();
        while (System.nanoTime() < deadline) {
            root.descendants().forEach(observed::add);
            observed.stream()
                    .sorted(Comparator.comparingInt(this::processDepth).reversed())
                    .forEach(this::destroyForciblyIfAlive);
            destroyForciblyIfAlive(root);
            if (!root.isAlive() && observed.stream().noneMatch(ProcessHandle::isAlive)) {
                return;
            }
            try {
                Thread.sleep(25L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        observed.forEach(this::destroyForciblyIfAlive);
        destroyForciblyIfAlive(root);
    }

    private int processDepth(ProcessHandle handle) {
        int depth = 0;
        ProcessHandle cursor = handle;
        while (true) {
            java.util.Optional<ProcessHandle> parent = cursor.parent();
            if (parent.isEmpty()) {
                return depth;
            }
            depth++;
            cursor = parent.get();
        }
    }

    private void destroyForciblyIfAlive(ProcessHandle handle) {
        if (handle.isAlive()) {
            handle.destroyForcibly();
        }
    }

    private String readBoundedBestEffort(Path path) {
        if (!Files.isRegularFile(path)) {
            return "";
        }
        int maximum = Math.max(1024, properties.getTraining().getMaxOutputBytes());
        try (java.io.InputStream input = Files.newInputStream(path);
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) >= 0) {
                int remaining = maximum - total;
                if (remaining <= 0) {
                    break;
                }
                int accepted = Math.min(read, remaining);
                output.write(buffer, 0, accepted);
                total += accepted;
            }
            return output.toString(java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return "";
        }
    }

    public record ExecutionResult(boolean successful, int exitCode, boolean timedOut, String output) {
    }
}
