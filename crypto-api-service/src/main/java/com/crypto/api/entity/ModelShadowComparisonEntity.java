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
 * 同一特征快照上的只读模型影子比较记录。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("model_shadow_comparisons")
public class ModelShadowComparisonEntity implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("comparison_id")
    private String comparisonId;

    @TableField("training_run_id")
    private String trainingRunId;

    @TableField("baseline_model_name")
    private String baselineModelName;

    @TableField("baseline_model_version")
    private String baselineModelVersion;

    @TableField("candidate_model_name")
    private String candidateModelName;

    @TableField("candidate_model_version")
    private String candidateModelVersion;

    @TableField("feature_snapshot_ref")
    private String featureSnapshotRef;

    @TableField("coverage_count")
    private Integer coverageCount;

    @TableField("difference_rate")
    private Double differenceRate;

    @TableField("failure_rate")
    private Double failureRate;

    @TableField("details_json")
    private String detailsJson;

    @TableField("operator")
    private String operator;

    @TableField("created_at")
    private LocalDateTime createdAt;
}
