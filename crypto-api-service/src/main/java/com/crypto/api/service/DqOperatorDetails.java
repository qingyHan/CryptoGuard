package com.crypto.api.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DQ 控制面的运维信息（操作人、备注、工单）只给 ADMIN / OPS（该约束 接口侧、该约束，D4-A）。
 * 普通用户读到的事件态、处置计划与历史保留其余字段。
 */
public final class DqOperatorDetails {

    private static final Set<String> OPERATOR_FIELDS = Set.of("operator", "note", "ticketId",
            "manualOverrideOperator", "manualOverrideNote", "manualOverrideTicketId");

    private DqOperatorDetails() {
    }

    /** 去掉任意深度的 operator、note、ticketId；人工接管与确认先转成键值视图。 */
    public static Object withoutOperatorDetails(Object value) {
        if (value instanceof DqIncidentMonitorService.DqManualOverrideSnapshot override) {
            return withoutOperatorDetails(override.toMap());
        }
        if (value instanceof DqIncidentMonitorService.DqIncidentAcknowledgement acknowledgement) {
            return withoutOperatorDetails(acknowledgement.toMap());
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, nested) -> {
                if (!OPERATOR_FIELDS.contains(String.valueOf(key))) {
                    copy.put(String.valueOf(key), withoutOperatorDetails(nested));
                }
            });
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            list.forEach(item -> copy.add(withoutOperatorDetails(item)));
            return copy;
        }
        return value;
    }
}
