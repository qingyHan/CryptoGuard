package com.crypto.collector.service;

import com.crypto.common.control.DqControlStateJson;
import com.crypto.common.control.DqRemediationControl;
import com.crypto.common.utils.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import java.util.List;
import java.util.Map;

/** 已验证的执行快照；读取失败不改变任何措施的原始期限。 */
record DqRemediationCommand(DqRemediationControl control, String incidentLifecycleStatus, ReadStatus readStatus) {
    enum ReadStatus { UNOBSERVED, CURRENT, UNAVAILABLE, DISABLED }

    private static final TypeReference<Map<String, Object>> PAYLOAD_TYPE = new TypeReference<>() {};

    static DqRemediationCommand inactive(String reason) {
        return inactive(reason, ReadStatus.UNOBSERVED);
    }

    static DqRemediationCommand inactive(String reason, ReadStatus readStatus) {
        long now = System.currentTimeMillis();
        return new DqRemediationCommand(new DqRemediationControl(DqRemediationControl.PROTOCOL_VERSION,
                List.of(), reason, "PASS", now, now, 0L), "CLOSED", readStatus);
    }

    static DqRemediationCommand fromPayload(Map<String, Object> payload, long nowMs) {
        return payload == null ? inactive("missing-plan", ReadStatus.CURRENT)
                : fromJson(DqControlStateJson.write(payload), nowMs);
    }

    static DqRemediationCommand fromJson(String json, long nowMs) {
        DqRemediationControl control = DqControlStateJson.read(json, DqRemediationControl.class);
        Map<String, Object> payload = JsonUtil.fromJsonOrThrow(json, PAYLOAD_TYPE);
        return new DqRemediationCommand(control.effectiveAt(nowMs),
                stringValue(payload.get("incidentLifecycleStatus")), ReadStatus.CURRENT);
    }

    DqRemediationCommand afterReadFailure(long nowMs) {
        // 本地时钟回退时不能把已确认租约变为损坏记录，也不能重写其原期限。
        var retained = nowMs < control.evaluatedAt() ? control : control.effectiveAt(nowMs);
        return new DqRemediationCommand(retained, incidentLifecycleStatus, ReadStatus.UNAVAILABLE);
    }

    boolean active() { return control.active(); }
    String action() { return control.action().name(); }
    String scope() { return control.scope().name(); }
    String exchange() { return control.exchange(); }
    List<String> suppressedSymbols() { return control.suppressedSymbols(); }
    List<String> suppressedSymbolsFor(String exchange) { return control.suppressedSymbolsFor(exchange); }
    boolean pauses(String exchange) { return control.pauses(exchange); }
    boolean pauseExchange() { return control.pauseExchange(); }
    boolean forceLoadShedding() { return control.forceLoadShedding(); }
    String reason() { return control.reason(); }
    String incidentStatus() { return control.incidentStatus(); }
    long expireAt() { return control.expireAt(); }
    long updatedAt() { return control.updatedAt(); }

    Map<String, Object> toMap() {
        Map<String, Object> payload = control.toMap();
        payload.put("incidentLifecycleStatus", incidentLifecycleStatus);
        payload.put("readStatus", readStatus.name());
        return payload;
    }

    private static String stringValue(Object value) {
        if (value == null) return "";
        if (value instanceof String text) return text.trim();
        throw new IllegalArgumentException("DQ remediation display metadata must be text");
    }
}
