package com.crypto.api.websocket;

import com.crypto.api.port.outbound.RealtimeEventPublisher;
import com.crypto.api.dto.AlertRealtimeView;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.ArbitrageAlertEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * WebSocket 推送服务
 * <p>
 * 基于 STOMP 协议的实时消息广播服务。
 * </p>
 * 
 * <h3>订阅主题 (Topic):</h3>
 * <ul>
 * <li>{@code /topic/tenant/{tenantId}/alerts}: 工作区共享告警</li>
 * <li>{@code /topic/tenant/{tenantId}/user/{userId}/alerts}: 用户私有告警</li>
 * <li>告警简报沿用同一范围，末段为 {@code alert-brief}</li>
 * <li>{@code /topic/price/{symbol}}: 实时价格更新</li>
 * </ul>
 */
@Slf4j
@Service
public class WebSocketPushService implements RealtimeEventPublisher {

    private final SimpMessagingTemplate messagingTemplate;

    /**
     * WS 推送事件时间滞后：推送时刻 − 告警触发时间（事件时间）。
     * 端到端延迟链的最后一段；经 setter 可选注入，无 MeterRegistry（部分测试上下文）时静默跳过。
     */
    private volatile io.micrometer.core.instrument.DistributionSummary pushLagSummary;
    private volatile io.micrometer.core.instrument.MeterRegistry meterRegistry;

    public WebSocketPushService(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMeterRegistry(io.micrometer.core.instrument.MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        if (meterRegistry != null) {
            this.pushLagSummary = io.micrometer.core.instrument.DistributionSummary
                    .builder("ws.push.event.time.lag.ms")
                    .description("WebSocket push lag: push time minus alert trigger (event) time (ms)")
                    .publishPercentileHistogram()
                    .maximumExpectedValue(120_000.0)
                    .register(meterRegistry);
        }
    }

    private void recordPushLag(AlertRecord alertRecord) {
        io.micrometer.core.instrument.DistributionSummary summary = pushLagSummary;
        if (summary == null || alertRecord.getTriggerTime() == null) {
            return;
        }
        long eventMs = com.crypto.common.utils.DateTimeUtil.utcDateTimeToTimestamp(alertRecord.getTriggerTime());
        long lagMs = System.currentTimeMillis() - eventMs;
        if (lagMs >= 0) {
            summary.record(lagMs);
        }
    }

    /**
     * 按告警的租户和用户范围推送
     * <p>
     * 私有告警不能发送到租户共享主题。
     * 消息会自动序列化为JSON格式发送。
     *
     * @param alertRecord 预警记录对象，不能为null
     */
    @Override
    public void pushAlert(AlertRecord alertRecord) {
        if (alertRecord == null) {
            log.warn("尝试推送空的预警记录");
            return;
        }
        try {
            messagingTemplate.convertAndSend(alertDestination(alertRecord, null),
                    AlertRealtimeView.from(alertRecord));
            recordPushLag(alertRecord);

            log.debug("推送预警到WebSocket：id={}，交易对={}，类型={}",
                    alertRecord.getId(), alertRecord.getSymbol(), alertRecord.getAlertType());

        } catch (Exception e) {
            log.error("通过WebSocket推送预警失败：{}", e.getMessage(), e);
            throw new IllegalStateException("alert_broker_publish_failed", e);
        }
    }

    /**
     * 推送预警消息到指定交易对的主题
     * <p>
     * 在已校验的告警范围后追加交易对，不改变原有访问权限。
     *
     * @param symbol      交易对符号，如"BTCUSDT"，不能为空
     * @param alertRecord 预警记录对象，不能为null
     */
    @Override
    public void pushAlertToSymbol(String symbol, AlertRecord alertRecord) {
        if (symbol == null || symbol.isBlank() || alertRecord == null) {
            log.warn("pushAlertToSymbol参数无效：交易对={}", symbol);
            return;
        }
        try {
            String destination = alertDestination(alertRecord, symbol);
            messagingTemplate.convertAndSend(destination, AlertRealtimeView.from(alertRecord));
            recordPushLag(alertRecord);

            log.debug("推送预警到WebSocket主题{}：id={}",
                    destination, alertRecord.getId());

        } catch (Exception e) {
            log.error("推送预警到交易对主题失败：{}", e.getMessage(), e);
            throw new IllegalStateException("alert_symbol_broker_publish_failed", e);
        }
    }

    private String alertDestination(AlertRecord alertRecord, String symbol) {
        String suffix = symbol == null ? "alerts" : "alerts/" + symbol.trim();
        Long tenantId = alertRecord == null ? null : alertRecord.getTenantId();
        return alertScopeDestination(tenantId, alertRecord.getUserId(), suffix);
    }

    private String alertScopeDestination(Long tenantId, Long userId, String suffix) {
        if (userId != null) {
            if (tenantId == null || tenantId <= 0 || userId <= 0) {
                throw new IllegalArgumentException("私有告警必须具有有效的租户和用户范围");
            }
            return "/topic/tenant/" + tenantId + "/user/" + userId + "/" + suffix;
        }
        return tenantDestination(tenantId, suffix);
    }

    private String tenantDestination(Long tenantId, String suffix) {
        return tenantId == null
                ? "/topic/" + suffix
                : "/topic/tenant/" + tenantId + "/" + suffix;
    }

    @Override
    public void pushAlertBrief(Long tenantId, Long userId, Map<String, Object> brief) {
        if (brief == null || brief.isEmpty()) {
            log.warn("尝试推送空的告警简报");
            return;
        }
        try {
            Map<String, Object> publicBrief = new java.util.LinkedHashMap<>(brief);
            publicBrief.remove("tenantId");
            publicBrief.remove("userId");
            messagingTemplate.convertAndSend(alertScopeDestination(tenantId, userId, "alert-brief"), publicBrief);
            log.debug("推送告警简报到WebSocket：alertId={}", brief.get("alertId"));
        } catch (Exception e) {
            // FR-34：与告警推送一致，记失败并上抛，由调用方决定如何记录（此前被吞掉）
            countFailure("alert-brief");
            log.error("通过WebSocket推送告警简报失败：{}", e.getMessage(), e);
            throw new IllegalStateException("alert_brief_broker_publish_failed", e);
        }
    }

    /**
     * 推送套利机会到全量主题。
     */
    @Override
    public void pushArbitrage(Object arbitragePayload) {
        if (arbitragePayload == null) {
            log.warn("尝试推送空的套利机会");
            return;
        }
        try {
            messagingTemplate.convertAndSend(destinationForPayload("/topic/arbitrage", arbitragePayload),
                    arbitragePayload);
            log.debug("推送套利机会到WebSocket全量主题");
        } catch (Exception e) {
            log.error("通过WebSocket推送套利机会失败：{}", e.getMessage(), e);
            throw new IllegalStateException("arbitrage_broker_publish_failed", e);
        }
    }

    /**
     * 推送套利机会到指定交易对主题。
     */
    @Override
    public void pushArbitrageToSymbol(String symbol, Object arbitragePayload) {
        if (symbol == null || symbol.isBlank() || arbitragePayload == null) {
            log.warn("pushArbitrageToSymbol参数无效：交易对={}", symbol);
            return;
        }
        try {
            String destination = destinationForPayload("/topic/arbitrage/" + symbol, arbitragePayload);
            messagingTemplate.convertAndSend(destination, arbitragePayload);
            log.debug("推送套利机会到WebSocket主题：{}", destination);
        } catch (Exception e) {
            log.error("推送套利机会到交易对主题失败：{}", e.getMessage(), e);
            throw new IllegalStateException("arbitrage_symbol_broker_publish_failed", e);
        }
    }

    private String destinationForPayload(String publicDestination, Object payload) {
        Long tenantId = payload instanceof ArbitrageAlertEvent event ? event.getTenantId() : null;
        if (tenantId == null || !publicDestination.startsWith("/topic/")) {
            return publicDestination;
        }
        return tenantDestination(tenantId, publicDestination.substring("/topic/".length()));
    }

    /**
     * 推送 DQ 隔离事件到全量主题。
     */
    @Override
    public void pushDqQuarantine(Object dqPayload) {
        if (dqPayload == null) {
            log.warn("尝试推送空的 DQ 隔离事件");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/dq-quarantine", dqPayload);
            log.debug("推送 DQ 隔离事件到 WebSocket 全量主题");
        } catch (Exception e) {
            log.error("通过 WebSocket 推送 DQ 隔离事件失败：{}", e.getMessage(), e);
            throw new IllegalStateException("dq_broker_publish_failed", e);
        }
    }

    /**
     * 推送 DQ 隔离事件到指定交易对主题。
     */
    @Override
    public void pushDqQuarantineToSymbol(String symbol, Object dqPayload) {
        if (symbol == null || symbol.isBlank() || dqPayload == null) {
            log.warn("pushDqQuarantineToSymbol 参数无效：交易对={}", symbol);
            return;
        }
        try {
            String destination = "/topic/dq-quarantine/" + symbol;
            messagingTemplate.convertAndSend(destination, dqPayload);
            log.debug("推送 DQ 隔离事件到 WebSocket 主题：{}", destination);
        } catch (Exception e) {
            log.error("推送 DQ 隔离事件到交易对主题失败：{}", e.getMessage(), e);
            throw new IllegalStateException("dq_symbol_broker_publish_failed", e);
        }
    }

    /**
     * 推送 DQ 事件态到工作台主题。
     */
    @Override
    public void pushDqIncident(Object incidentPayload) {
        if (incidentPayload == null) {
            log.warn("尝试推送空的 DQ 事件态");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/dq-quarantine/incident", incidentPayload);
            log.debug("推送 DQ 事件态到 WebSocket 主题");
        } catch (Exception e) {
            // FR-34：此前吞掉失败，DqIncidentStateSubmitter 恒记「已广播」
            countFailure("dq-incident");
            log.error("通过 WebSocket 推送 DQ 事件态失败：{}", e.getMessage(), e);
            throw new IllegalStateException("dq_incident_broker_publish_failed", e);
        }
    }

    private void countFailure(String topic) {
        io.micrometer.core.instrument.MeterRegistry registry = meterRegistry;
        if (registry != null) {
            registry.counter("websocket.push.failures", "topic", topic).increment();
        }
    }

    /**
     * 推送价格更新到指定交易对
     * <p>
     * 客户端需要订阅 /topic/price/{symbol} 主题
     *
     * @param symbol    交易对符号
     * @param priceData 价格数据
     */
    /**
     * 每个 symbol 价格推送的节流间隔（毫秒）。
     * 热门 symbol（BTC/ETH）每秒可能数百次价格刷新，若全部推到 STOMP 会撑爆 outbound buffer；
     * 通过 100ms 节流把推送上限降到 ≤10Hz，前端动效仍然丝滑。
     */
    private static final long PRICE_PUSH_MIN_INTERVAL_MS = 100L;
    private static final int MAX_PRICE_THROTTLE_KEYS = 4096;
    private static final long PRICE_THROTTLE_RETENTION_MS = 10 * 60_000L;
    private final Map<String, AtomicLong> lastPricePushTs = new ConcurrentHashMap<>();

    public void pushPriceUpdate(String symbol, Object priceData) {
        if (symbol == null || symbol.isBlank() || priceData == null) {
            return;
        }
        long now = System.currentTimeMillis();
        AtomicLong last = lastPricePushTs.computeIfAbsent(symbol, k -> new AtomicLong(0L));
        long prev = last.get();
        if (now - prev < PRICE_PUSH_MIN_INTERVAL_MS) {
            return; // 节流：保留最旧一次窗口内的推送，丢弃后续
        }
        if (!last.compareAndSet(prev, now)) {
            return; // 竞争丢失也视为已被其他线程刚刚推送，跳过
        }
        evictStalePriceThrottleKeys(now);
        try {
            String destination = "/topic/price/" + symbol;
            messagingTemplate.convertAndSend(destination, priceData);

            log.trace("推送价格更新到WebSocket主题：{}", destination);

        } catch (Exception e) {
            log.error("推送价格更新失败：{}", e.getMessage(), e);
        }
    }

    /** 限制按 symbol 建立的节流状态，避免恶意/脏 symbol 长期占用堆内存。 */
    private void evictStalePriceThrottleKeys(long now) {
        if (lastPricePushTs.size() <= MAX_PRICE_THROTTLE_KEYS) {
            return;
        }
        long cutoff = now - PRICE_THROTTLE_RETENTION_MS;
        lastPricePushTs.entrySet().removeIf(entry -> entry.getValue().get() < cutoff);
        if (lastPricePushTs.size() > MAX_PRICE_THROTTLE_KEYS) {
            var iterator = lastPricePushTs.keySet().iterator();
            if (iterator.hasNext()) {
                lastPricePushTs.remove(iterator.next());
            }
        }
    }

    /** STOMP 用户队列以连接认证时的租户与用户作为路由键。 */
    public static String notificationUserKey(long tenantId, long userId) {
        return tenantId + ":" + userId;
    }

    @Override
    public boolean pushToUser(long tenantId, long userId, Object message) {
        if (tenantId <= 0 || userId <= 0 || message == null) {
            log.warn("站内通知缺少有效的接收范围或载荷: tenantId={}, userId={}", tenantId, userId);
            return false;
        }
        try {
            messagingTemplate.convertAndSendToUser(notificationUserKey(tenantId, userId), "/queue/notifications", message);
            return true;
        } catch (Exception e) {
            log.error("站内通知推送失败: tenantId={}, userId={}, failureType={}",
                    tenantId, userId, e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 广播系统消息
     * <p>
     * 客户端需要订阅 /topic/system 主题
     *
     * @param message 系统消息
     */
    @Override
    public void broadcastSystemMessage(Object message) {
        if (message == null) {
            log.warn("尝试广播空的系统消息");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/system", message);

            log.info("广播系统消息");

        } catch (Exception e) {
            log.error("广播系统消息失败：{}", e.getMessage(), e);
        }
    }
}
