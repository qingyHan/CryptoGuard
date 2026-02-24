package com.crypto.api.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 数据保留策略
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("data_retention_policies")
public class DataRetentionPolicy implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("layer")
    private String layer;

    @TableField("ttl_days")
    private Integer ttlDays;

    @TableField("compress_codec")
    private String compressCodec;

    @TableField("archive_enabled")
    private Integer archiveEnabled;

    @TableField("active_window")
    private String activeWindow;

    @TableField("enabled")
    private Integer enabled;

    @TableField("updated_by")
    private Long updatedBy;

    @TableField("updated_at")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    @TableField("created_at")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}

