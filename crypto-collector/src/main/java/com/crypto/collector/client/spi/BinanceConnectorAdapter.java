package com.crypto.collector.client.spi;

import com.crypto.collector.client.BinanceWebSocketClient;
import com.crypto.collector.client.WebSocketConnectionStability;
import com.crypto.common.entity.TradeEvent;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Binance 交易所连接器适配器
 * <p>
 * 将 {@link BinanceWebSocketClient} 包装为 {@link ExchangeConnector} 接口实现。
 * 每个 Binance symbol 对应一个独立的适配器实例（与原有单 symbol 一 client 的模型一致）。
 * </p>
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
public class BinanceConnectorAdapter implements ExchangeConnector {

    private final URI uri;
    private final String symbol;
    private final AtomicLong lastMessageTs = new AtomicLong(0);

    private volatile BinanceWebSocketClient client;
    private volatile Consumer<TradeEvent> tradeHandler;

    public BinanceConnectorAdapter(URI uri, String symbol, Consumer<TradeEvent> tradeHandler) {
        this.uri         = uri;
        this.symbol      = symbol;
        this.tradeHandler = tradeHandler;
    }

    @Override
    public String getExchangeName() {
        return "binance";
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
        BinanceWebSocketClient existing = client;
        BinanceWebSocketClient candidate = createClient(uri, symbol, event -> {
            lastMessageTs.set(System.currentTimeMillis());
            tradeHandler.accept(event);
        });
        try {
            candidate.connectBlocking();
            if (!WebSocketConnectionStability.remainsOpen(candidate)) {
                throw new IllegalStateException(
                        "Binance WebSocket not stable post-handshake, state=" + candidate.getReadyState());
            }
            client = candidate;
            closeQuietly(existing, candidate);
        } catch (Exception e) {
            closeQuietly(candidate, existing);
            throw e;
        }
        log.info("[BinanceConnector] connected for symbol={}", symbol);
    }

    @Override
    public void subscribe(List<String> symbols, Consumer<TradeEvent> handler) {
        this.tradeHandler = handler;
        // BinanceWebSocketClient handles stream subscription via the URL path; nothing extra needed.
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
            log.warn("[BinanceConnector] sendMessage skipped — not connected (symbol={})", symbol);
        }
    }

    @Override
    public long getLastMessageTimestampMs() {
        return lastMessageTs.get();
    }

    BinanceWebSocketClient createClient(URI targetUri, String targetSymbol, Consumer<TradeEvent> handler) {
        return new BinanceWebSocketClient(targetUri, targetSymbol, handler);
    }

    private void closeQuietly(BinanceWebSocketClient clientToClose, BinanceWebSocketClient retainedClient) {
        if (clientToClose == null || clientToClose == retainedClient) {
            return;
        }
        try {
            clientToClose.close();
        } catch (Exception failure) {
            log.debug("Best-effort Binance connector close failed: type={}",
                    failure.getClass().getSimpleName());
        }
    }
}
