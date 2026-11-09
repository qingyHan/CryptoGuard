package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.backtest.BacktestJob;
import com.crypto.api.service.backtest.BacktestJobService;
import com.crypto.common.utils.DateTimeUtil;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.regex.Pattern;

/**
 * 回测任务（FR-13）：提交后立即返回，按任务 ID 轮询状态，成功后按 {@code runId} 读取结果
 * （{@code GET /api/backtests/runs/{runId}}）。同步接口 {@code POST /runs} 保留。
 */
@RestController
@RequestMapping("/api/backtests/jobs")
public class BacktestJobController {

    private static final Pattern JOB_ID_PATTERN = Pattern.compile("[a-f0-9]{32}");

    private final BacktestJobService jobService;

    public BacktestJobController(BacktestJobService jobService) {
        this.jobService = jobService;
    }

    /**
     * 任务的对外视图。时间为 epoch 毫秒；没有发生的为 null（JSON 中省略）。
     * {@code phase} 只说明做到哪一步，不给百分比。
     */
    public record BacktestJobView(String jobId, String status, String phase, boolean cancelRequested,
            String runId, String dataSource, String engineMode, String dataVersion, Integer errorCode,
            String errorMessage, Long createdAt, Long startedAt, Long finishedAt) {

        static BacktestJobView of(BacktestJob job) {
            BacktestJob.RunRef run = job.run();
            return new BacktestJobView(job.jobId(), job.status().name(), job.phase().name(), job.cancelRequested(),
                    job.runId(), run == null ? null : run.dataSource(), run == null ? null : run.engineMode(),
                    run == null ? null : run.dataVersion(), job.errorCode(), job.errorMessage(),
                    millis(job.createdAt()), millis(job.startedAt()), millis(job.finishedAt()));
        }

        private static Long millis(LocalDateTime utc) {
            return utc == null ? null : DateTimeUtil.utcDateTimeToInstant(utc).toEpochMilli();
        }
    }

    @PostMapping
    public ApiResponse<BacktestJobView> submit(@Valid @RequestBody BacktestParams params) {
        return ApiResponse.success(BacktestJobView.of(jobService.submit(params)));
    }

    @GetMapping("/{jobId}")
    public ApiResponse<BacktestJobView> get(@PathVariable String jobId) {
        return ApiResponse.success(BacktestJobView.of(jobService.get(checked(jobId))));
    }

    /** 取消：排队中立即结束；执行中在下一个检查点停止（返回时可能仍为 RUNNING、cancelRequested=true）。 */
    @DeleteMapping("/{jobId}")
    public ApiResponse<BacktestJobView> cancel(@PathVariable String jobId) {
        return ApiResponse.success(BacktestJobView.of(jobService.cancel(checked(jobId))));
    }

    private static String checked(String jobId) {
        if (!JOB_ID_PATTERN.matcher(jobId).matches()) {
            throw new BusinessException(BizCode.BACKTEST_PARAM_INVALID, "invalid jobId format");
        }
        return jobId;
    }
}
