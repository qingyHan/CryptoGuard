package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;

/**
 * 训练任务接纳边界。
 *
 * <p>Java API 不再在自身进程中启动 Python 或 shell。正式训练由独立 worker
 * 通过受控任务队列接管；在 worker profile 尚未配置时，这个适配器只返回
 * {@code TRAINING_NOT_SCHEDULED}，不会把“请求已受理”误报成训练完成。</p>
 *
 * <p>保留这个小型适配器是为了让现有治理服务继续拥有统一的生命周期/租约接口，
 * 后续接入远程任务客户端时只替换该适配器，不改变审批与审计边界。</p>
 */
@Component
public class ControlledModelTrainingExecutor {

    public ControlledModelTrainingExecutor(ModelProperties properties) {
        // 依赖保留在构造函数中，确保训练相关配置仍由统一配置绑定；当前不读取请求参数启动进程。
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
        if (lifecycleDeadlineNanos <= System.nanoTime()) {
            throw new ModelTrainingGovernanceService.TrainingLifecycleTimeoutException(
                    "training full lifecycle deadline expired");
        }
        leaseCheck.assertUsable();
        return new ExecutionResult(false, -1, false, "TRAINING_NOT_SCHEDULED");
    }

    public record ExecutionResult(boolean successful, int exitCode, boolean timedOut, String output) {
    }
}
