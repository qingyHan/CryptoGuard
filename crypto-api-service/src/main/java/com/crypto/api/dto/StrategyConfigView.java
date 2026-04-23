package com.crypto.api.dto;

import com.crypto.api.entity.StrategyConfig;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Builder;
import lombok.Value;

import java.time.Instant;
import java.util.Map;

/**
 * 策略配置对外视图
 */
@Value
@Builder
public class StrategyConfigView {
    Long id;
    String strategyName;
    String strategyType;
    String symbols;
    Boolean enabled;
    Map<String, Object> parameters;
    Long triggerCount;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    Instant lastTriggerTime;
    String description;
    Long tenantId;
    Long userId;
    String visibility;
    Integer version;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    Instant createdAt;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    Instant updatedAt;

    public static StrategyConfigView from(StrategyConfig strategyConfig) {
        if (strategyConfig == null) {
            return null;
        }
        return StrategyConfigView.builder()
                .id(strategyConfig.getId())
                .strategyName(strategyConfig.getStrategyName())
                .strategyType(strategyConfig.getStrategyType())
                .symbols(strategyConfig.getSymbols())
                .enabled(strategyConfig.getEnabled())
                .parameters(strategyConfig.getParameters())
                .triggerCount(strategyConfig.getTriggerCount())
                .lastTriggerTime(strategyConfig.getLastTriggerTime() == null
                        ? null
                        : DateTimeUtil.utcDateTimeToInstant(strategyConfig.getLastTriggerTime()))
                .description(strategyConfig.getDescription())
                .tenantId(strategyConfig.getTenantId())
                .userId(strategyConfig.getUserId())
                .visibility(strategyConfig.getVisibility())
                .version(strategyConfig.getVersion())
                .createdAt(strategyConfig.getCreatedAt() == null
                        ? null
                        : DateTimeUtil.utcDateTimeToInstant(strategyConfig.getCreatedAt()))
                .updatedAt(strategyConfig.getUpdatedAt() == null
                        ? null
                        : DateTimeUtil.utcDateTimeToInstant(strategyConfig.getUpdatedAt()))
                .build();
    }
}
