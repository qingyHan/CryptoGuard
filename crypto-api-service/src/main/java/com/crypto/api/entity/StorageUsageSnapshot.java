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
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 存储占用快照
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("storage_usage_snapshots")
public class StorageUsageSnapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("ts")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime ts;

    @TableField("mysql_bytes")
    private Long mysqlBytes;

    @TableField("clickhouse_bytes")
    private Long clickhouseBytes;

    @TableField("kafka_bytes")
    private Long kafkaBytes;

    @TableField("lakehouse_bytes")
    private Long lakehouseBytes;

    @TableField("docker_wsl_bytes")
    private Long dockerWslBytes;

    @TableField("growth_rate")
    private BigDecimal growthRate;

    @TableField("metadata")
    private String metadata;

    @TableField("created_at")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;
}

