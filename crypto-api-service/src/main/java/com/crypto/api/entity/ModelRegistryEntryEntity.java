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
 * Physical model registry entry for model artifact governance.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("model_registry_entries")
public class ModelRegistryEntryEntity implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("role")
    private String role;

    @TableField("model_name")
    private String modelName;

    @TableField("model_version")
    private String modelVersion;

    @TableField("feature_version")
    private String featureVersion;

    @TableField("training_window")
    private String trainingWindow;

    @TableField("artifact_uri")
    private String artifactUri;

    @TableField("artifact_sha256")
    private String artifactSha256;

    @TableField("training_dataset")
    private String trainingDataset;

    @TableField("metrics_json")
    private String metricsJson;

    @TableField("status")
    private String status;

    @TableField("registered_by")
    private String registeredBy;

    @TableField("promoted_at")
    private LocalDateTime promotedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
