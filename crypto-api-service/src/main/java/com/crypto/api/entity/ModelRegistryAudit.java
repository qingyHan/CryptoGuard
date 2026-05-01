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
 * Audit row for model registry artifact changes.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("model_registry_audits")
public class ModelRegistryAudit implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("model_registry_id")
    private Long modelRegistryId;

    @TableField("model_name")
    private String modelName;

    @TableField("model_version")
    private String modelVersion;

    @TableField("change_type")
    private String changeType;

    @TableField("status")
    private String status;

    @TableField("artifact_uri")
    private String artifactUri;

    @TableField("artifact_sha256")
    private String artifactSha256;

    @TableField("reason")
    private String reason;

    @TableField("operator")
    private String operator;

    @TableField("created_at")
    private LocalDateTime createdAt;
}
