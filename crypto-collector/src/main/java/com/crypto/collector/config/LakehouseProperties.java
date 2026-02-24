package com.crypto.collector.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Lakehouse落地配置
 */
@Data
@Component
@ConfigurationProperties(prefix = "lakehouse")
public class LakehouseProperties {

    /**
     * 是否启用落地
     */
    private boolean enabled = false;

    /**
     * ODS原始数据路径
     */
    private String odsPath = "lakehouse/ods";

    /**
     * DWD标准化数据路径
     */
    private String dwdPath = "lakehouse/dwd";

    /**
     * 刷盘间隔（毫秒）
     */
    private long flushIntervalMs = 5000;

    /**
     * 内存缓冲队列大小
     */
    private int bufferSize = 2000;

    /**
     * 是否启用Parquet落地
     */
    private boolean parquetEnabled = false;

    /**
     * Parquet落地路径
     */
    private String parquetPath = "lakehouse/parquet";

    /**
     * Parquet批量写入大小
     */
    private int parquetBatchSize = 1000;

    /**
     * Parquet刷盘间隔（毫秒）
     */
    private long parquetFlushIntervalMs = 10000;
}
