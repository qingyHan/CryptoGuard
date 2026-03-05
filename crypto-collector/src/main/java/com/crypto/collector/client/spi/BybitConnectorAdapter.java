package com.crypto.collector.client.spi;

import com.crypto.collector.client.BybitWebSocketClient;
import com.crypto.common.entity.TradeEvent;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Bybit 交易所连接器适配器
 * <p>
 * 将 {@link BybitWebSocketClient} 包装为 {@link ExchangeConnector} 接口实现。
 * Bybit 使用单连接多订阅模式，一个适配器实例可覆盖多个交易对，
 * 与原有 {@code DataCollectorService} 中的 Bybit 接入策略一致。
 * </p>
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
public class BybitConnectorAdapter implements ExchangeConnector {

    private final URI uri;
    private volatile List<String> symbols;
    private final AtomicLong lastMessageTs = new AtomicLong(0);

    private volatile BybitWebSocketClient client;
    private volatile Consumer<TradeEvent> tradeHandler;

    public BybitConnectorAdapter(URI uri, List<String> symbols, Consumer<TradeEvent> tradeHandler) {
        this.uri         = uri;
        this.symbols     = new ArrayList<>(symbols);
        this.tradeHandler = tradeHandler;
    }

    @Override
    public String getExchangeName() {
        return "bybit";
    }

    @Override
    public List<String> getSubscribedSymbols() {
        return Collections.unmodifiableList(symbols);
    }

    @Override
    public void connect() throws Exception {
        if (client != null && client.isOpen()) {
            return;
        }
        if (client != null) {
            try { client.close(); } catch (Exception ignore) { /* best-effort */ }
            client = null;
        }
        client = new BybitWebSocketClient(uri, symbols, event -> {
            lastMessageTs.set(System.currentTimeMillis());
            tradeHandler.accept(event);
        });
        client.connectBlocking();
        log.info("[BybitConnector] connected for {} symbols", symbols.size());
    }

    @Override
    public void subscribe(List<String> newSymbols, Consumer<TradeEvent> handler) {
        this.symbols     = new ArrayList<>(newSymbols);
        this.tradeHandler = handler;
        // BybitWebSocketClient subscribes on onOpen(); reconnect to pick up new symbols.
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
            log.warn("[BybitConnector] sendMessage skipped — not connected");
        }
    }

    @Override
    public long getLastMessageTimestampMs() {
        return lastMessageTs.get();
    }
}
