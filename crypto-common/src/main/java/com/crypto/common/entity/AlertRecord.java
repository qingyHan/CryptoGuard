package com.crypto.common.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 预警记录实体类 - 系统预警数据模型
 * 
 * 本类代表系统生成的一条预警记录，存储了市场异常情况的详细信息。
 * 
 * 预警生成来源：
 * - Flink预警引擎：基于流数据实时检测（价格异常、交易量异常、巨鲸交易）
 * - 策略监控服务：基于用户配置的策略检测（StrategyMonitorService）
 * 
 * 数据存储：
 * - MySQL：alert_records表，持久化存储所有预警记录
 * - Kafka：crypto-alerts主题，用于Flink作业之间传递预警数据
 * - Redis：缓存最新预警，用于实时推送
 * 
 * 预警类型（AlertType）：
 * - PRICE_SPIKE：价格暴涨（价格上涨超过阈值）
 * - PRICE_DROP：价格暴跌（价格下跌超过阈值）
 * - VOLUME_ANOMALY：交易量异常（交易量超过历史均值3倍）
 * - WHALE_TRADE：巨鲸交易（单笔交易金额超过阈值）
 * - VOLATILITY_SURGE：波动率激增（市场波动异常）
 * - TREND_REVERSAL：趋势反转（价格趋势发生反转）
 * 
 * 严重程度（AlertSeverity）：
 * - LOW：低（涨跌幅1-3%）
 * - MEDIUM：中（涨跌幅3-10%）
 * - HIGH：高（涨跌幅10-20%）
 * - CRITICAL：紧急（涨跌幅>20%）
 * 
 * 字段说明：
 * - alertId：预警唯一标识，格式：alert-{timestamp}-{random}
 * - strategyId：关联的策略ID（如果是由用户策略触发的预警）
 * - changePercent：价格变化百分比，正数表示上涨，负数表示下跌
 * - metadata：扩展信息（JSON格式），可存储额外数据
 * - isRead：是否已读，用于前端标记用户是否已查看
 * 
 * 数据流向：Flink作业/策略监控服务 → 生成AlertRecord → 保存到MySQL →
 * WebSocket推送给前端 → 前端展示在预警列表中
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName(value = "alert_records", autoResultMap = true)
public class AlertRecord implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 主键ID
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 预警唯一标识
     */
    private String alertId;

    /**
     * 预警类型
     */
    private AlertType alertType;

    /**
     * 交易对符号
     */
    private String symbol;

    /**
     * 严重程度
     */
    private AlertSeverity severity;

    /**
     * 触发时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime triggerTime;

    /**
     * 当前价格
     */
    private BigDecimal currentPrice;

    /**
     * 涨跌幅百分比
     */
    private BigDecimal changePercent;

    /**
     * 预警消息
     */
    private String message;

    /**
     * 元数据(JSON格式)
     */
    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> metadata;// 在Java中是Map<String, Object>类型，在数据库中是JSON字符串

    /**
     * 关联的策略ID（可为空，非策略触发的预警为空）
     */
    private Long strategyId;

    /**
     * 是否已读: 0-未读, 1-已读
     */
    private Boolean isRead;

    /**
     * 创建时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    /**
     * 更新时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    /**
     * 生成预警ID
     * 格式: alert-{timestamp}-{random}
     */
    public static String generateAlertId() {
        return "alert-" + System.currentTimeMillis() + "-" + (int) (Math.random() * 10000);
    }
}
