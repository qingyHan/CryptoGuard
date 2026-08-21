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
 * 人工触发的受控模型训练运行记录。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("model_training_runs")
public class ModelTrainingRunEntity implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("run_id")
    private String runId;

    @TableField("operator")
    private String operator;

    @TableField("status")
    private String status;

    @TableField("lease_token")
    private String leaseToken;

    @TableField("heartbeat_at")
    private LocalDateTime heartbeatAt;

    @TableField("lease_expires_at")
    private LocalDateTime leaseExpiresAt;

    @TableField("lifecycle_deadline_at")
    private LocalDateTime lifecycleDeadlineAt;

    @TableField("request_json")
    private String requestJson;

    @TableField("dataset_snapshot_json")
    private String datasetSnapshotJson;

    @TableField("training_dataset")
    private String trainingDataset;

    @TableField("training_window")
    private String trainingWindow;

    @TableField("feature_version")
    private String featureVersion;

    @TableField("sample_count")
    private Integer sampleCount;

    @TableField("model_name")
    private String modelName;

    @TableField("model_version")
    private String modelVersion;

    @TableField("artifact_uri")
    private String artifactUri;

    @TableField("artifact_sha256")
    private String artifactSha256;

    @TableField("scorecard_json")
    private String scorecardJson;

    @TableField("failure_code")
    private String failureCode;

    @TableField("failure_reason")
    private String failureReason;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("completed_at")
    private LocalDateTime completedAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
