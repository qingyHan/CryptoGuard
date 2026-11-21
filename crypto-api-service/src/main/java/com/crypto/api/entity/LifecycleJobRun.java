package com.crypto.api.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 生命周期作业运行记录
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("lifecycle_job_runs")
public class LifecycleJobRun implements Serializable {

    private static final long serialVersionUID = 1L;
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("job_id")
    private String jobId;

    @TableField("job_type")
    private String jobType;

    @TableField("trigger_mode")
    private String triggerMode;

    @TableField("status")
    private String status;

    @JsonIgnore
    @TableField(value = "claim_token", updateStrategy = FieldStrategy.ALWAYS)
    private String claimToken;

    @JsonIgnore
    @TableField(value = "lease_until", updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime leaseUntil;

    @TableField("attempt_count")
    private Integer attemptCount;

    @TableField("start_at")
    private LocalDateTime startAt;

    @TableField(value = "end_at", updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime endAt;

    @TableField(value = "bytes_before", updateStrategy = FieldStrategy.ALWAYS)
    private Long bytesBefore;

    @TableField(value = "bytes_after", updateStrategy = FieldStrategy.ALWAYS)
    private Long bytesAfter;

    @TableField(value = "reclaimed_bytes", updateStrategy = FieldStrategy.ALWAYS)
    private Long reclaimedBytes;

    @TableField(value = "error_summary", updateStrategy = FieldStrategy.ALWAYS)
    private String errorSummary;

    @TableField("created_by")
    private Long createdBy;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}

