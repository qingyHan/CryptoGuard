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
 * 回测运行标签
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("backtest_run_tags")
public class BacktestRunTag implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("run_id")
    private String runId;

    @TableField("tag_key")
    private String tagKey;

    @TableField("tag_value")
    private String tagValue;

    @TableField("created_at")
    private LocalDateTime createdAt;
}

