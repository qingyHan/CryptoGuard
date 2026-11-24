package com.crypto.api.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("DQ 运维信息剥离（FR-28 接口侧 / N-11）")
class DqOperatorDetailsTest {

    @Test
    @DisplayName("当前接管与确认、各段历史（含嵌套）去掉操作人、备注与工单，其余照留")
    @SuppressWarnings("unchecked")
    void operatorDetailsAreRemovedEverywhere() {
        DqIncidentMonitorService.DqManualOverrideSnapshot override = new DqIncidentMonitorService.DqManualOverrideSnapshot(
                true, "PAUSE_EXCHANGE_AND_REDUCE_LOAD", "EXCHANGE", "OKX", List.of("BTC-USDT"), true, true,
                "ops-amy", "manual containment", "INC-42", 1L, 2L);
        DqIncidentMonitorService.DqIncidentAcknowledgement ack = new DqIncidentMonitorService.DqIncidentAcknowledgement(
                true, "ops-ben", "acked", "INC-42", "ALERT", "degraded", 1L, 2L);
        List<Map<String, Object>> history = List.of(Map.of(
                "changeType", "ACTIVATED",
                "operator", "ops-amy",
                "next", Map.of("action", "PAUSE", "note", "n", "ticketId", "INC-1")));

        Map<String, Object> publicOverride = (Map<String, Object>) DqOperatorDetails.withoutOperatorDetails(override);
        Map<String, Object> publicAck = (Map<String, Object>) DqOperatorDetails.withoutOperatorDetails(ack);
        List<Map<String, Object>> publicHistory = (List<Map<String, Object>>) DqOperatorDetails.withoutOperatorDetails(history);

        assertThat(publicOverride).containsEntry("action", "PAUSE_EXCHANGE_AND_REDUCE_LOAD")
                .doesNotContainKeys("operator", "note", "ticketId");
        assertThat(publicAck).containsEntry("incidentStatus", "ALERT").doesNotContainKeys("operator", "note", "ticketId");
        assertThat(publicHistory.get(0)).containsEntry("changeType", "ACTIVATED").doesNotContainKey("operator");
        assertThat((Map<String, Object>) publicHistory.get(0).get("next"))
                .containsEntry("action", "PAUSE").doesNotContainKeys("note", "ticketId");
        assertThat(DqOperatorDetails.withoutOperatorDetails(null)).isNull();
    }
}
