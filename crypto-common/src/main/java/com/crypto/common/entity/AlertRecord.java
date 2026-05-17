package com.crypto.common.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertLifecycleStatus;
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
 * <p>
 * 本类代表系统生成的一条预警记录，用于存储市场异常情况（如价格暴涨、巨鲸交易等）。
 * 它是系统各组件间传递预警信息的核心载体。
 * </p>
 *
 * <h3>数据流向：</h3>
 * <p>
 * Flink预警引擎 / 策略监控服务 &rarr; 生成 {@code AlertRecord} &rarr; Kafka (crypto-alerts) &rarr; API服务 &rarr; 持久化MySQL / WebSocket推送前端
 * </p>
 *
 * <p><b>[H-X3 已知架构债]</b> 本类同时承担"事件 DTO"与"MyBatis 持久化对象"双重角色，
 * 通过 {@code @TableField} / {@code @TableName} / {@code JacksonTypeHandler} 将 mybatis-plus
 * 依赖泄漏到 crypto-common；下游 Flink/Collector 模块被迫间接引入持久层依赖。
 * 后续应拆分为：
 * <ul>
 *   <li>{@code AlertRecord}（本类，纯 DTO，移除所有 MyBatis 注解）</li>
 *   <li>{@code AlertRecordPO extends AlertRecord}（仅在 crypto-api-service 内，承载 MyBatis 元信息）</li>
 *   <li>mapper 接口改用 {@code AlertRecordPO}</li>
 * </ul>
 * 由于该改动需要同步更新所有 mapper.xml 与 service 层引用，先以本注释标记债务。</p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 * @see com.crypto.common.enums.AlertType
 * @see com.crypto.common.enums.AlertSeverity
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
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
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
     * <p>[H-X2] 为防止外部直接修改内部 Map，setter 做防御性拷贝；
     * Lombok 生成的 setMetadata 会被本类显式方法覆盖。</p>
     */
    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> metadata;// 在Java中是Map<String, Object>类型，在数据库中是JSON字符串

    /** [H-X2] 显式 setter：传入 Map 做不可变拷贝，避免被外部 mutate 影响实体内部状态。 */
    public void setMetadata(Map<String, Object> metadata) {
        this.metadata = (metadata == null) ? null : Map.copyOf(metadata);
    }

    /**
     * 关联的策略ID（可为空，非策略触发的预警为空）
     */
    private Long strategyId;

    /**
     * 租户ID
     */
    private Long tenantId;

    /**
     * 用户ID
     */
    private Long userId;

    /**
     * 来源交易所
     */
    private String sourceExchange;

    /**
     * 数据质量分
     */
    private BigDecimal dqScore;

    /**
     * 生命周期状态: OPEN / ACKED / RESOLVED
     */
    private AlertLifecycleStatus lifecycleStatus;

    /**
     * 去重指纹，用于将同一交易对、同一规则族的重复预警收敛为一条活跃事件
     */
    private String fingerprint;

    /**
     * 同一指纹被聚合的次数
     */
    private Integer dedupCount;

    /**
     * 首次出现时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
    private LocalDateTime firstSeenAt;

    /**
     * 最近出现时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
    private LocalDateTime lastSeenAt;

    /**
     * 解除时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
    private LocalDateTime resolvedAt;

    /**
     * 重复预警降噪窗口截止时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
    private LocalDateTime suppressedUntil;

    /**
     * 路由通道: realtime / priority / suppressed
     */
    private String routingChannel;

    /**
     * 是否已读: 0-未读, 1-已读
     */
    private Boolean isRead;

    /**
     * 创建时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
    private LocalDateTime createdAt;

    /**
     * 更新时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "UTC")
    private LocalDateTime updatedAt;

    /**
     * 生成预警ID（保留兼容路径；Flink 链路推荐使用业务确定性 hash，见 H-F1）。
     * 格式: alert-{epochMs}-{8hex}
     * [L-X3] 同步 Javadoc 与实现，恢复 timestamp 前缀，便于按时间排序排障。
     */
    public static String generateAlertId() {
        long ts = System.currentTimeMillis();
        String rand = Long.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextLong() & 0xFFFFFFFFL);
        return "alert-" + ts + "-" + rand;
    }
}
