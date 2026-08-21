package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlledModelTrainingExecutorTest {

    @Test
    void invalidTimeoutShouldFailBeforeStartingTrainer() throws Exception {
        Path repositoryRoot = Files.createTempDirectory("training-invalid-config");
        Path tools = repositoryRoot.resolve("tools/model");
        Files.createDirectories(tools);
        Path started = repositoryRoot.resolve("started.txt");
        Files.writeString(tools.resolve("train_signal_model.py"), """
                import pathlib
                import sys
                pathlib.Path(sys.argv[1]).write_text("started")
                """);
        ModelProperties properties = new ModelProperties();
        properties.getTraining().setPythonExecutable(testPythonExecutable());
        properties.getTraining().setTimeoutMs(0);
        ControlledModelTrainingExecutor executor = new ControlledModelTrainingExecutor(properties);

        assertThrows(IllegalStateException.class, () -> executor.execute(
                repositoryRoot,
                repositoryRoot.resolve("var/model-training/run-invalid"),
                List.of(started.toString()),
                System.nanoTime() - 1L,
                () -> { }));

        assertFalse(Files.exists(started));
    }

    @Test
    void leaseLossShouldTerminateSpawnedProcessTree() throws Exception {
        Path repositoryRoot = Files.createTempDirectory("training-lease-loss");
        Path tools = repositoryRoot.resolve("tools/model");
        Files.createDirectories(tools);
        Path childPid = repositoryRoot.resolve("child.pid");
        Files.writeString(tools.resolve("train_signal_model.py"), """
                import pathlib
                import subprocess
                import sys
                import time

                child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"])
                pathlib.Path(sys.argv[1]).write_text(str(child.pid))
                time.sleep(60)
                """);
        ModelProperties properties = new ModelProperties();
        properties.getTraining().setPythonExecutable(testPythonExecutable());
        properties.getTraining().setTimeoutMs(60_000);
        properties.getTraining().setLeaseDurationMs(30_000);
        ControlledModelTrainingExecutor executor = new ControlledModelTrainingExecutor(properties);
        AtomicInteger leaseChecks = new AtomicInteger();

        ModelTrainingGovernanceService.TrainingLeaseLostException failure = assertThrows(
                ModelTrainingGovernanceService.TrainingLeaseLostException.class,
                () -> executor.execute(
                        repositoryRoot,
                        repositoryRoot.resolve("var/model-training/run-lease-loss"),
                        List.of(childPid.toString()),
                        System.nanoTime() + Duration.ofSeconds(30).toNanos(),
                        () -> {
                            if (leaseChecks.incrementAndGet() > 2) {
                                throw new ModelTrainingGovernanceService.TrainingLeaseLostException("lease lost");
                            }
                        }));

        assertEquals("lease lost", failure.getMessage());
        assertTrue(Files.isRegularFile(childPid));
        long pid = Long.parseLong(Files.readString(childPid).trim());
        assertFalse(waitForAlive(pid, Duration.ofSeconds(5)), "spawned trainer child remained alive after lease loss");
    }

    @Test
    void timeoutShouldTerminateSpawnedProcessTree() throws Exception {
        Path repositoryRoot = Files.createTempDirectory("training-process-tree");
        Path tools = repositoryRoot.resolve("tools/model");
        Files.createDirectories(tools);
        Path childPid = repositoryRoot.resolve("child.pid");
        Files.writeString(tools.resolve("train_signal_model.py"), """
                import pathlib
                import subprocess
                import sys
                import time

                child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"])
                pathlib.Path(sys.argv[1]).write_text(str(child.pid))
                time.sleep(60)
                """);
        ModelProperties properties = new ModelProperties();
        properties.getTraining().setPythonExecutable(testPythonExecutable());
        properties.getTraining().setTimeoutMs(1_000);
        ControlledModelTrainingExecutor executor = new ControlledModelTrainingExecutor(properties);

        ControlledModelTrainingExecutor.ExecutionResult result = executor.execute(
                repositoryRoot,
                repositoryRoot.resolve("var/model-training/run-timeout"),
                List.of(childPid.toString()),
                System.nanoTime() + Duration.ofSeconds(1).toNanos(),
                () -> { });

        assertTrue(result.timedOut());
        assertTrue(Files.isRegularFile(childPid));
        long pid = Long.parseLong(Files.readString(childPid).trim());
        assertFalse(waitForAlive(pid, Duration.ofSeconds(5)), "spawned trainer child remained alive after timeout");
    }

    private boolean waitForAlive(long pid, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            boolean alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
            if (!alive) {
                return false;
            }
            Thread.sleep(50);
        }
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private String testPythonExecutable() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")
                ? "python"
                : "python3";
    }
}
