package com.crypto.collector.client;

import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.OrderBookLevel;
import com.crypto.common.utils.SymbolUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Binance 盘口深度 WebSocket 客户端（部分深度推流，{@code <symbol>@depth20@100ms}）。
 * <p>
 * 部分深度推流的特点：每条消息即一份 top-N 已排序快照，<b>无需增量重建本地簿</b>，
 * 因此本客户端是无状态的——丢消息/重连不会污染簿，下一条快照自然恢复。
 * </p>
 *
 * <p><b>注意</b>：部分深度推流的 {@code data} 载荷<u>不含 symbol 字段</u>，symbol 只出现在
 * combined-stream 的 {@code stream} 字段（如 {@code btcusdt@depth20@100ms}）。本客户端从
 * {@code stream} 名解析 symbol；单流模式（无 stream 字段）回落到构造时传入的单 symbol。</p>
 *
 */
@Slf4j
public class BinanceDepthWebSocketClient extends WebSocketClient {

    private static final long HEARTBEAT_INTERVAL_SECONDS = 30L;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String connectionLabel;
    /** 单流模式下的 symbol 回退（combined 模式下为 null，从 stream 字段取） */
    private final String fallbackSourceSymbol;
    private final Consumer<DepthEvent> depthHandler;
    private volatile ScheduledFuture<?> heartbeatTask;

    public BinanceDepthWebSocketClient(URI serverUri, List<String> sourceSymbols,
                                       Consumer<DepthEvent> depthHandler) {
        super(serverUri);
        this.connectionLabel = (sourceSymbols == null || sourceSymbols.isEmpty())
                ? "binance-depth" : String.join(",", sourceSymbols);
        this.fallbackSourceSymbol = (sourceSymbols != null && sourceSymbols.size() == 1)
                ? sourceSymbols.get(0) : null;
        this.depthHandler = depthHandler;
        this.setConnectionLostTimeout(60);
    }

    @Override
    public void onOpen(ServerHandshake handshakedata) {
        log.info("Depth WebSocket connected: {} - Status: {}", connectionLabel, handshakedata.getHttpStatus());
        startHeartbeat();
    }

    @Override
    public void onMessage(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        try {
            JsonNode root = MAPPER.readTree(message);
            if (root == null || root.isNull() || root.has("result")) {
                return;
            }
            // combined stream: {"stream":"btcusdt@depth20@100ms","data":{...}}
            String streamSourceSymbol = null;
            JsonNode payload = root;
            if (root.has("stream") && root.has("data")) {
                streamSourceSymbol = extractSymbolFromStream(root.get("stream").asText());
                payload = root.get("data");
            }
            String sourceSymbol = streamSourceSymbol != null ? streamSourceSymbol : fallbackSourceSymbol;
            DepthEvent event = parseDepth(payload, sourceSymbol);
            if (event != null && event.isValid()) {
                depthHandler.accept(event);
            }
        } catch (Exception e) {
            // 报文解析异常可能含原始载荷，不将价格字段或服务异常内容写入日志。
            log.warn("盘口报文处理失败：connection={}, reason={}", connectionLabel, e.getClass().getSimpleName());
        }
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        if (remote) {
            log.debug("Depth WebSocket closed (remote): {} - Code: {}, Reason: {}", connectionLabel, code, reason);
        } else {
            log.warn("Depth WebSocket closed (local): {} - Code: {}, Reason: {}", connectionLabel, code, reason);
        }
        stopHeartbeat();
        // 重连由 DepthCollectorService 监控线程负责。
    }

    @Override
    public void onError(Exception ex) {
        if (WebSocketErrorClassifier.isConnectivityError(ex)) {
            log.warn("Depth WebSocket connectivity error for {}: {}", connectionLabel, ex.getMessage());
        } else {
            log.error("Depth WebSocket error for {}: {}", connectionLabel, ex.getMessage(), ex);
        }
    }

    // ── parsing ──────────────────────────────────────────────────────────────

    /** 从 "btcusdt@depth20@100ms" 取 "btcusdt"。 */
    private String extractSymbolFromStream(String stream) {
        if (stream == null || stream.isBlank()) {
            return null;
        }
        int at = stream.indexOf('@');
        return at > 0 ? stream.substring(0, at) : stream;
    }

    private DepthEvent parseDepth(JsonNode payload, String sourceSymbol) {
        if (payload == null || payload.isNull() || sourceSymbol == null || sourceSymbol.isBlank()) {
            return null;
        }
        long now = System.currentTimeMillis();
        List<OrderBookLevel> bids = parseLevels(payload.get("bids"));
        List<OrderBookLevel> asks = parseLevels(payload.get("asks"));
        if (bids.isEmpty() && asks.isEmpty()) {
            return null;
        }

        Long eventTime = optionalPositiveLong(payload.get("E"));
        Long lastUpdateId = optionalPositiveLong(payload.get("lastUpdateId"));

        return DepthEvent.builder()
                .symbol(SymbolUtils.normalizeSymbol(sourceSymbol))
                .sourceSymbol(sourceSymbol.toUpperCase(Locale.ROOT))
                .exchange("binance")
                .eventTime(eventTime != null ? eventTime : now)
                .eventTimeSource(eventTime != null ? "EXCHANGE" : "RECEIVED")
                .ingestTime(now)
                .lastUpdateId(lastUpdateId)
                .bids(bids)
                .asks(asks)
                .build();
    }

    /** 解析 [["price","qty"], ...]。Binance 部分深度已排序（bids 降序、asks 升序），保持原序。 */
    private List<OrderBookLevel> parseLevels(JsonNode arr) {
        List<OrderBookLevel> levels = new ArrayList<>();
        if (arr == null || !arr.isArray()) {
            throw new IllegalArgumentException("盘口档位数组缺失或无效");
        }
        for (JsonNode lv : arr) {
            if (lv == null || !lv.isArray() || lv.size() != 2) {
                throw new IllegalArgumentException("盘口档位格式无效");
            }
            try {
                BigDecimal price = new BigDecimal(lv.get(0).asText());
                BigDecimal qty = new BigDecimal(lv.get(1).asText());
                if (price.signum() <= 0 || qty.signum() < 0) {
                    throw new IllegalArgumentException("盘口价格或数量无效");
                }
                // 零数量没有挂单；负值和无法解析的档位不能被静默删除后当作完整快照。
                if (qty.compareTo(BigDecimal.ZERO) > 0) {
                    levels.add(new OrderBookLevel(price, qty));
                }
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("盘口档位数值无效", invalid);
            }
        }
        return levels;
    }

    private Long optionalPositiveLong(JsonNode value) {
        if (value == null || value.isNull()) return null;
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new IllegalArgumentException("盘口时间或更新序号无效");
        }
        return value.longValue();
    }

    // ── heartbeat ────────────────────────────────────────────────────────────

    private void startHeartbeat() {
        cancelHeartbeatTask();
        heartbeatTask = WebSocketHeartbeatExecutor.shared().scheduleAtFixedRate(() -> {
            if (!isOpen()) return;
            try {
                sendPing();
            } catch (Exception e) {
                log.debug("Failed to send Binance depth heartbeat for {}: {}", connectionLabel, e.getMessage());
            }
        }, HEARTBEAT_INTERVAL_SECONDS, HEARTBEAT_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    private void cancelHeartbeatTask() {
        ScheduledFuture<?> task = heartbeatTask;
        if (task != null) {
            task.cancel(true);
            heartbeatTask = null;
        }
    }

    private void stopHeartbeat() {
        cancelHeartbeatTask();
    }

    public String getConnectionLabel() {
        return connectionLabel;
    }
}
