package com.crypto.api.cognition.impl;

import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.ModelPredictionSource;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 机器学习模型预测信号的 SPI 接口实现类。
 * <p>
 * 用于在事件发生时刻，从 ClickHouse 查询该时刻最新的模型预测决策、推荐动作与评分。
 * </p>
 *
 */
@Slf4j
@Service
public class ModelPredictionSourceImpl implements ModelPredictionSource {

    private final FeatureModelRepository featureModelRepository;

    public ModelPredictionSourceImpl(FeatureModelRepository featureModelRepository) {
        this.featureModelRepository = featureModelRepository;
    }

    /**
     * 获取最邻近指定事件触发时刻的模型预测信号详情。
     *
     * @param trigger 触发事件
     * @return 包含模型预测分值、方向、版本的 Map 结构，若无数据则返回空 Map
     */
    @Override
    public Map<String, Object> predictionAt(MarketEvent trigger) {
        if (trigger == null) {
            log.warn("模型预测抓取拦截：触发事件(MarketEvent)为 null");
            return Collections.emptyMap();
        }

        String symbol = trigger.getSymbol();
        LocalDateTime triggerTime = trigger.getTriggerTime();

        if (symbol == null || symbol.isBlank() || triggerTime == null) {
            log.warn("模型预测抓取拦截：交易对或触发时间无效。symbol={}, triggerTime={}", symbol, triggerTime);
            return Collections.emptyMap();
        }

        Map<String, Object> result = featureModelRepository.queryModelPredictionAt(symbol, triggerTime);
        if (result.isEmpty()) {
            return result;
        }
        Map<String, Object> prediction = new LinkedHashMap<>(result);
        LocalDateTime decidedAt = (LocalDateTime) result.get("ts");
        prediction.put("ts", decidedAt == null ? null : decidedAt.toInstant(ZoneOffset.UTC).toString());
        // 此历史读模型未保存评分语义，不能按模型名称推断为概率。
        prediction.put("score_semantics", "UNKNOWN");
        prediction.put("source", "ads_model_active_decision");
        prediction.put("provenance", "DERIVED");
        return prediction;
    }
}
