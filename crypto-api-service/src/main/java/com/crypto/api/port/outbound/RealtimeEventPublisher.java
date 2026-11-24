package com.crypto.api.port.outbound;

import com.crypto.common.entity.AlertRecord;

import java.util.Map;

/**
 * 应用层实时事件出口；传输适配器负责主题命名和与 REST 一致的访问范围。
 */
public interface RealtimeEventPublisher {

    void pushAlert(AlertRecord alertRecord);

    void pushAlertToSymbol(String symbol, AlertRecord alertRecord);

    /** 简报必须携带原告警范围，禁止将用户私有内容降级到租户或公共广播。 */
    void pushAlertBrief(Long tenantId, Long userId, Map<String, Object> brief);

    void pushArbitrage(Object arbitragePayload);

    void pushArbitrageToSymbol(String symbol, Object arbitragePayload);

    void pushDqQuarantine(Object dqPayload);

    void pushDqQuarantineToSymbol(String symbol, Object dqPayload);

    void pushDqIncident(Object incidentPayload);

    boolean pushToUser(long tenantId, long userId, Object message);

    void broadcastSystemMessage(Object message);
}
