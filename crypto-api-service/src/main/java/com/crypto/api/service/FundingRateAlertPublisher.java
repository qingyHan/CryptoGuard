package com.crypto.api.service;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** 把资金费率告警送入统一 {@code crypto-alerts} 摄入链路。 */
@Slf4j
@Component
public class FundingRateAlertPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;

    public FundingRateAlertPublisher(
            @Qualifier("reliableKafkaTemplate") KafkaTemplate<String, String> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    public void publish(List<AlertRecord> alerts) {
        if (alerts == null || alerts.isEmpty()) {
            return;
        }
        for (AlertRecord alert : alerts) {
            kafkaTemplate.send(KafkaTopics.CRYPTO_ALERTS, alert.getSymbol(), JsonUtil.toJson(alert))
                    .whenComplete((result, error) -> {
                        if (error != null) {
                            log.warn("资金费率告警发布失败: alertId={}, type={}",
                                    alert.getAlertId(), error.getClass().getSimpleName());
                        }
                    });
        }
    }
}
