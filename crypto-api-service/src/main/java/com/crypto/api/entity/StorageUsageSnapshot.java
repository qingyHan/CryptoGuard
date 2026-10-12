package com.crypto.api.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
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
    private LocalDateTime ts;

    @TableField(value = "mysql_bytes", insertStrategy = FieldStrategy.ALWAYS)
    private Long mysqlBytes;

    @TableField(value = "clickhouse_bytes", insertStrategy = FieldStrategy.ALWAYS)
    private Long clickhouseBytes;

    @TableField(value = "kafka_bytes", insertStrategy = FieldStrategy.ALWAYS)
    private Long kafkaBytes;

    @TableField(value = "lakehouse_bytes", insertStrategy = FieldStrategy.ALWAYS)
    private Long lakehouseBytes;

    @TableField(value = "docker_wsl_bytes", insertStrategy = FieldStrategy.ALWAYS)
    private Long dockerWslBytes;

    @TableField("growth_rate")
    private BigDecimal growthRate;

    @TableField("metadata")
    private String metadata;

    @TableField("created_at")
    private LocalDateTime createdAt;
}

