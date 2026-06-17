package com.crypto.api.websocket;

import com.crypto.common.entity.AlertRecord;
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
 *   <li>{@code /topic/alerts}: 所有预警广播</li>
 *   <li>{@code /topic/alerts/{symbol}}: 特定币种预警</li>
 *   <li>{@code /topic/alert-brief}: 告警自动简报</li>
 *   <li>{@code /topic/market-stats}: 市场统计数据</li>
 *   <li>{@code /topic/price/{symbol}}: 实时价格更新</li>
 * </ul>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class WebSocketPushService {

    private final SimpMessagingTemplate messagingTemplate;

    /**
     * [P0-1 可观测性] WS 推送事件时间滞后：推送时刻 − 告警触发时间（事件时间）。
     * 端到端延迟链的最后一段；经 setter 可选注入，无 MeterRegistry（部分测试上下文）时静默跳过。
     */
    private volatile io.micrometer.core.instrument.DistributionSummary pushLagSummary;

    public WebSocketPushService(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMeterRegistry(io.micrometer.core.instrument.MeterRegistry meterRegistry) {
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
     * 推送预警消息到所有订阅的客户端
     * <p>
     * 客户端需要订阅 /topic/alerts 主题才能接收消息。
     * 消息会自动序列化为JSON格式发送。
     *
     * @param alertRecord 预警记录对象，不能为null
     */
    public void pushAlert(AlertRecord alertRecord) {
        if (alertRecord == null) {
            log.warn("尝试推送空的预警记录");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/alerts", alertRecord);
            recordPushLag(alertRecord);

            log.debug("推送预警到WebSocket：id={}，交易对={}，类型={}",
                    alertRecord.getId(), alertRecord.getSymbol(), alertRecord.getAlertType());

        } catch (Exception e) {
            log.error("通过WebSocket推送预警失败：{}", e.getMessage(), e);
        }
    }

    /**
     * 推送预警消息到指定交易对的主题
     * <p>
     * 客户端需要订阅 /topic/alerts/{symbol} 主题才能接收特定交易对的预警消息。
     * 例如：订阅 /topic/alerts/BTCUSDT 可以只接收BTCUSDT的预警。
     *
     * @param symbol      交易对符号，如"BTCUSDT"，不能为空
     * @param alertRecord 预警记录对象，不能为null
     */
    public void pushAlertToSymbol(String symbol, AlertRecord alertRecord) {
        if (symbol == null || symbol.isBlank() || alertRecord == null) {
            log.warn("pushAlertToSymbol参数无效：交易对={}", symbol);
            return;
        }
        try {
            String destination = "/topic/alerts/" + symbol;
            messagingTemplate.convertAndSend(destination, alertRecord);
            recordPushLag(alertRecord);

            log.debug("推送预警到WebSocket主题{}：id={}",
                    destination, alertRecord.getId());

        } catch (Exception e) {
            log.error("推送预警到交易对主题失败：{}", e.getMessage(), e);
        }
    }

    public void pushAlertBrief(Map<String, Object> brief) {
        if (brief == null || brief.isEmpty()) {
            log.warn("尝试推送空的告警简报");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/alert-brief", brief);
            log.debug("推送告警简报到WebSocket：alertId={}", brief.get("alertId"));
        } catch (Exception e) {
            log.error("通过WebSocket推送告警简报失败：{}", e.getMessage(), e);
        }
    }

    /**
     * 推送市场统计数据
     * <p>
     * 客户端需要订阅 /topic/market-stats 主题
     *
     * @param statistics 市场统计数据
     */
    public void pushMarketStats(Map<String, Object> statistics) {
        if (statistics == null || statistics.isEmpty()) {
            log.warn("尝试推送空的统计数据");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/market-stats", statistics);

            log.debug("推送市场统计数据到WebSocket");

        } catch (Exception e) {
            log.error("通过WebSocket推送市场统计数据失败：{}", e.getMessage(), e);
        }
    }

    /**
     * 推送套利机会到全量主题。
     */
    public void pushArbitrage(Object arbitragePayload) {
        if (arbitragePayload == null) {
            log.warn("尝试推送空的套利机会");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/arbitrage", arbitragePayload);
            log.debug("推送套利机会到WebSocket全量主题");
        } catch (Exception e) {
            log.error("通过WebSocket推送套利机会失败：{}", e.getMessage(), e);
        }
    }

    /**
     * 推送套利机会到指定交易对主题。
     */
    public void pushArbitrageToSymbol(String symbol, Object arbitragePayload) {
        if (symbol == null || symbol.isBlank() || arbitragePayload == null) {
            log.warn("pushArbitrageToSymbol参数无效：交易对={}", symbol);
            return;
        }
        try {
            String destination = "/topic/arbitrage/" + symbol;
            messagingTemplate.convertAndSend(destination, arbitragePayload);
            log.debug("推送套利机会到WebSocket主题：{}", destination);
        } catch (Exception e) {
            log.error("推送套利机会到交易对主题失败：{}", e.getMessage(), e);
        }
    }

    /**
     * 推送 DQ 隔离事件到全量主题。
     */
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
        }
    }

    /**
     * 推送 DQ 隔离事件到指定交易对主题。
     */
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
        }
    }

    /**
     * 推送 DQ 事件态到工作台主题。
     */
    public void pushDqIncident(Object incidentPayload) {
        if (incidentPayload == null) {
            log.warn("尝试推送空的 DQ 事件态");
            return;
        }
        try {
            messagingTemplate.convertAndSend("/topic/dq-quarantine/incident", incidentPayload);
            log.debug("推送 DQ 事件态到 WebSocket 主题");
        } catch (Exception e) {
            log.error("通过 WebSocket 推送 DQ 事件态失败：{}", e.getMessage(), e);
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
     * [L-A3] 每个 symbol 价格推送的节流间隔（毫秒）。
     * 热门 symbol（BTC/ETH）每秒可能数百次价格刷新，若全部推到 STOMP 会撑爆 outbound buffer；
     * 通过 100ms 节流把推送上限降到 ≤10Hz，前端动效仍然丝滑。
     */
    private static final long PRICE_PUSH_MIN_INTERVAL_MS = 100L;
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
        try {
            String destination = "/topic/price/" + symbol;
            messagingTemplate.convertAndSend(destination, priceData);

            log.trace("推送价格更新到WebSocket主题：{}", destination);

        } catch (Exception e) {
            log.error("推送价格更新失败：{}", e.getMessage(), e);
        }
    }

    /**
     * 推送消息到指定用户
     * <p>
     * 客户端需要订阅 /user/queue/notifications 队列
     *
     * @param username 用户名
     * @param message  消息内容
     */
    public boolean pushToUser(String username, Object message) {
        if (username == null || username.isBlank() || message == null) {
            log.warn("pushToUser参数无效：用户名={}", username);
            return false;
        }
        try {
            messagingTemplate.convertAndSendToUser(username, "/queue/notifications", message);

            log.debug("推送消息给用户：{}", username);
            return true;

        } catch (Exception e) {
            log.error("推送消息给用户失败：{}", e.getMessage(), e);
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
