package com.crypto.api.cognition;

import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.model.CaseReference;
import com.crypto.cognition.evidence.model.DataProvenance;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.common.entity.AlertRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

/** Why 与自动索引共用持久告警快照；读取者与原告警所有者不是同一概念。 */
@Slf4j
public final class AlertCaseEvent {
    private AlertCaseEvent() {
    }

    public static MarketEvent from(AlertRecord alert, ObjectMapper mapper, CaseReader reader) {
        if (alert == null || alert.getTenantId() == null || alert.getDedupCount() == null
                || alert.getTriggerTime() == null || alert.getSymbol() == null || alert.getSymbol().isBlank()
                || alert.getUserId() != null && alert.getUserId() <= 0) {
            throw new IllegalArgumentException("case_alert_fact_required");
        }
        CaseReference reference = new CaseReference(alert.getTenantId(), alert.getAlertId(), alert.getDedupCount());
        String payload;
        try {
            payload = mapper.writeValueAsString(alert.getMetadata());
        } catch (JsonProcessingException failure) {
            log.warn("告警取证省略无法序列化的可选元数据: reason={}", failure.getClass().getSimpleName());
            payload = null;
        }
        return MarketEvent.builder().eventId(alert.getAlertId())
                .eventType(alert.getAlertType() == null ? "ALERT" : alert.getAlertType().name())
                .severity(alert.getSeverity() == null ? null : alert.getSeverity().name())
                .symbol(alert.getSymbol()).triggerTime(alert.getTriggerTime()).message(alert.getMessage())
                .payloadJson(payload).provenance(DataProvenance.DERIVED)
                .caseReference(reference).caseOwnerId(alert.getUserId()).caseReader(reader).build();
    }
}
