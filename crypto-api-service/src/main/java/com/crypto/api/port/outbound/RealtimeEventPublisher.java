package com.crypto.api.port.outbound;

import com.crypto.common.entity.AlertRecord;

import java.util.Map;

/**
 * Application-owned outbound port for publishing realtime events.
 *
 * <p>Business services depend on this contract rather than a concrete WebSocket transport.
 * Transport adapters own destination naming, delivery policy, and failure handling.</p>
 */
public interface RealtimeEventPublisher {

    void pushAlert(AlertRecord alertRecord);

    void pushAlertToSymbol(String symbol, AlertRecord alertRecord);

    void pushAlertBrief(Map<String, Object> brief);

    void pushArbitrage(Object arbitragePayload);

    void pushArbitrageToSymbol(String symbol, Object arbitragePayload);

    void pushDqQuarantine(Object dqPayload);

    void pushDqQuarantineToSymbol(String symbol, Object dqPayload);

    void pushDqIncident(Object incidentPayload);

    boolean pushToUser(String username, Object message);

    void broadcastSystemMessage(Object message);
}
