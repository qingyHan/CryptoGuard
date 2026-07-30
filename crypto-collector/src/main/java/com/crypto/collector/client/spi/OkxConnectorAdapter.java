package com.crypto.collector.client.spi;

import com.crypto.collector.client.OkxWebSocketClient;
import com.crypto.collector.client.WebSocketConnectionStability;
import com.crypto.common.entity.TradeEvent;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * OKX 交易所连接器适配器
 * <p>
 * 将 {@link OkxWebSocketClient} 包装为 {@link ExchangeConnector} 接口实现，
 * 实现接入层与传输实现的解耦。
 * 每个 OKX symbol 对应一个独立的 {@code OkxConnectorAdapter} 实例（与原有单 symbol 一 client 的模型一致）。
 * </p>
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
public class OkxConnectorAdapter implements ExchangeConnector {

    private final URI uri;
    private final String symbol;
    private final AtomicLong lastMessageTs = new AtomicLong(0);

    private volatile OkxWebSocketClient client;
    private volatile Consumer<TradeEvent> tradeHandler;

    public OkxConnectorAdapter(URI uri, String symbol, Consumer<TradeEvent> tradeHandler) {
        this.uri        = uri;
        this.symbol     = symbol;
        this.tradeHandler = tradeHandler;
    }

    @Override
    public String getExchangeName() {
        return "okx";
    }

    @Override
    public List<String> getSubscribedSymbols() {
        return Collections.singletonList(symbol);
    }

    @Override
    public void connect() throws Exception {
        if (client != null && client.isOpen()) {
            return;
        }
        OkxWebSocketClient existing = client;
        OkxWebSocketClient candidate = createClient(uri, symbol, event -> {
            lastMessageTs.set(System.currentTimeMillis());
            tradeHandler.accept(event);
        });
        try {
            candidate.connectBlocking();
            if (!WebSocketConnectionStability.remainsOpen(candidate)) {
                throw new IllegalStateException(
                        "OKX WebSocket not stable post-handshake, state=" + candidate.getReadyState());
            }
            client = candidate;
            closeQuietly(existing, candidate);
        } catch (Exception e) {
            closeQuietly(candidate, existing);
            throw e;
        }
        log.info("[OkxConnector] connected for symbol={}", symbol);
    }

    @Override
    public void subscribe(List<String> symbols, Consumer<TradeEvent> handler) {
        this.tradeHandler = handler;
        // OkxWebSocketClient subscribes automatically on onOpen(); nothing extra needed here.
    }

    @Override
    public void disconnect() throws Exception {
        if (client != null) {
            client.close();
            client = null;
        }
    }

    @Override
    public boolean isOpen() {
        return client != null && client.isOpen();
    }

    @Override
    public boolean isClosed() {
        return client == null || client.isClosed();
    }

    @Override
    public void sendMessage(String message) {
        if (client != null && client.isOpen()) {
            client.send(message);
        } else {
            log.warn("[OkxConnector] sendMessage skipped — not connected (symbol={})", symbol);
        }
    }

    @Override
    public long getLastMessageTimestampMs() {
        return lastMessageTs.get();
    }

    OkxWebSocketClient createClient(URI targetUri, String targetSymbol, Consumer<TradeEvent> handler) {
        return new OkxWebSocketClient(targetUri, targetSymbol, handler);
    }

    private void closeQuietly(OkxWebSocketClient clientToClose, OkxWebSocketClient retainedClient) {
        if (clientToClose == null || clientToClose == retainedClient) {
            return;
        }
        try {
            clientToClose.close();
        } catch (Exception failure) {
            log.debug("Best-effort OKX connector close failed: type={}",
                    failure.getClass().getSimpleName());
        }
    }
}
