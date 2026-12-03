package com.crypto.api.dto;

import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.service.StrategyEvaluationObservations;
import com.crypto.api.service.StrategyParameterRules;
import com.crypto.common.utils.DateTimeUtil;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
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
    /**
     * 按引擎的参数规则检查出的问题，与 {@code POST /strategies/validate} 的逐项格式相同；合规时为空。
     * 已启用而有问题的策略，引擎会跳过、不会触发。
     */
    java.util.List<StrategyParameterRules.Problem> parameterProblems;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    StrategyEvaluationObservations.Observation evaluation;

    public static StrategyConfigView from(StrategyConfig strategyConfig) {
        return from(strategyConfig, null);
    }

    public static StrategyConfigView from(StrategyConfig strategyConfig,
            StrategyEvaluationObservations.Observation evaluation) {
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
                .parameterProblems(StrategyParameterRules.check(
                        strategyConfig.getStrategyType(), strategyConfig.getParameters()))
                .evaluation(evaluation)
                .build();
    }
}
