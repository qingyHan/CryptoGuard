package com.crypto.api.entity;

import com.baomidou.mybatisplus.annotation.IdType;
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

    @TableField("start_at")
    private LocalDateTime startAt;

    @TableField("end_at")
    private LocalDateTime endAt;

    @TableField("bytes_before")
    private Long bytesBefore;

    @TableField("bytes_after")
    private Long bytesAfter;

    @TableField("reclaimed_bytes")
    private Long reclaimedBytes;

    @TableField("error_summary")
    private String errorSummary;

    @TableField("created_by")
    private Long createdBy;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}

