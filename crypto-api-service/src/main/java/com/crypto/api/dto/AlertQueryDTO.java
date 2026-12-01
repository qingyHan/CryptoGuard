package com.crypto.api.dto;

import com.crypto.api.exception.BusinessException;
import com.crypto.common.enums.AlertLifecycleStatus;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;

/**
 * 预警查询DTO
 * 用于预警列表查询的参数封装
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AlertQueryDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 交易对符号(支持模糊查询)
     */
    private String symbol;

    /**
     * 预警类型
     */
    private AlertType alertType;

    /**
     * 严重程度
     */
    private AlertSeverity severity;

    /**
     * 是否已读: null-全部, true-已读, false-未读
     */
    private Boolean isRead;

    /**
     * 生命周期状态
     */
    private AlertLifecycleStatus lifecycleStatus;

    /**
     * 开始时间。支持 ISO-8601 UTC instant 或受控 UTC 文本格式。
     */
    private String startTime;

    /**
     * 结束时间。支持 ISO-8601 UTC instant 或受控 UTC 文本格式。
     */
    private String endTime;

    /**
     * 当前页码(从1开始)
     */
    private Long current;

    /**
     * 每页大小
     */
    private Long size;

    /**
     * 排序字段: trigger_time, created_at, severity
     */
    private String orderBy;

    /**
     * 排序方向: asc, desc
     */
    private String orderDirection;

    /**
     * 初始化默认值
     */
    public void initDefaults() {
        if (current == null || current < 1) {
            current = 1L;
        }
        if (size == null || size < 1) {
            size = 20L;
        }
        if (size > 100) {
            size = 100L; // 限制最大每页100条
        }
        if (orderBy == null || orderBy.isEmpty()) {
            orderBy = "trigger_time";
        }
        if (orderDirection == null || orderDirection.isEmpty()) {
            orderDirection = "desc";
        }
    }

    /**
     * 验证时间范围
     *
     * @return true-有效, false-无效
     */
    public boolean isValidTimeRange() {
        LocalDateTime parsedStartTime = getParsedStartTime();
        LocalDateTime parsedEndTime = getParsedEndTime();
        if (parsedStartTime != null && parsedEndTime != null) {
            return !parsedStartTime.isAfter(parsedEndTime);
        }
        return true;
    }

    public LocalDateTime getParsedStartTime() {
        return parse(startTime, "startTime");
    }

    public LocalDateTime getParsedEndTime() {
        return parse(endTime, "endTime");
    }

    /** 格式错误为 400 并指明参数（此前 DateTimeParseException 落到 500）。 */
    private static LocalDateTime parse(String raw, String name) {
        try {
            return DateTimeUtil.parseUtcDateTimeFlexible(raw);
        } catch (DateTimeParseException ex) {
            throw BusinessException.badRequest(
                    name + " 格式错误，期望 UTC ISO-8601 或 yyyy-MM-dd HH:mm:ss");
        }
    }
}
