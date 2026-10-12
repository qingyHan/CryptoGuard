package com.crypto.collector.client;

import com.crypto.common.entity.DepthEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * BinanceDepthWebSocketClient 报文解析单测（不建真实连接，直接驱动 onMessage）。
 */
class BinanceDepthWebSocketClientTest {

    private static final URI DUMMY = URI.create("wss://example.invalid/stream");

    private BinanceDepthWebSocketClient client(AtomicReference<DepthEvent> sink, String... symbols) {
        return new BinanceDepthWebSocketClient(DUMMY, List.of(symbols), sink::set);
    }

    @Test
    void parsesCombinedStreamPayload_symbolFromStreamName() {
        AtomicReference<DepthEvent> sink = new AtomicReference<>();
        BinanceDepthWebSocketClient c = client(sink); // combined: symbol 来自 stream 字段

        String msg = """
            {"stream":"btcusdt@depth20@100ms","data":{
              "lastUpdateId": 123456,
              "E": 1717000000000,
              "bids": [["60000.10","1.5"],["60000.00","2.0"]],
              "asks": [["60000.20","0.8"],["60000.30","3.0"]]
            }}""";
        c.onMessage(msg);

        DepthEvent e = sink.get();
        assertThat(e).isNotNull();
        assertThat(e.getSymbol()).isEqualTo("BTC-USDT");
        assertThat(e.getSourceSymbol()).isEqualTo("BTCUSDT");
        assertThat(e.getExchange()).isEqualTo("binance");
        assertThat(e.getLastUpdateId()).isEqualTo(123456L);
        assertThat(e.getEventTime()).isEqualTo(1717000000000L);
        assertThat(e.getEventTimeSource()).isEqualTo("EXCHANGE");
        // bids 降序、asks 升序保持交易所原序
        assertThat(e.bestBid().doubleValue()).isEqualTo(60000.10);
        assertThat(e.bestAsk().doubleValue()).isEqualTo(60000.20);
        assertThat(e.midPrice().doubleValue()).isEqualTo(60000.15);
        assertThat(e.getBids()).hasSize(2);
        assertThat(e.getAsks()).hasSize(2);
    }

    @Test
    void singleStreamPayload_usesFallbackSymbol() {
        AtomicReference<DepthEvent> sink = new AtomicReference<>();
        BinanceDepthWebSocketClient c = client(sink, "ETHUSDT"); // 单流：无 stream 字段，用回退 symbol

        String msg = """
            {"lastUpdateId": 9, "bids": [["3000.5","2.0"]], "asks": [["3001.0","1.0"]]}""";
        c.onMessage(msg);

        DepthEvent e = sink.get();
        assertThat(e).isNotNull();
        assertThat(e.getSymbol()).isEqualTo("ETH-USDT");
        assertThat(e.getSourceSymbol()).isEqualTo("ETHUSDT");
    }

    @Test
    void zeroQuantityLevelsAreSkipped() {
        AtomicReference<DepthEvent> sink = new AtomicReference<>();
        BinanceDepthWebSocketClient c = client(sink, "BTCUSDT");

        String msg = """
            {"bids": [["60000","0"],["59999","1.0"]], "asks": [["60001","0.0"]]}""";
        c.onMessage(msg);

        DepthEvent e = sink.get();
        assertThat(e).isNotNull();
        // 量为 0 的撤单档位被剔除：bids 仅 1 档、asks 0 档
        assertThat(e.getBids()).hasSize(1);
        assertThat(e.getAsks()).isEmpty();
        assertThat(e.bestBid().doubleValue()).isEqualTo(59999.0);
    }

    @Test
    void resultAckAndEmptyMessagesIgnored() {
        AtomicReference<DepthEvent> sink = new AtomicReference<>();
        BinanceDepthWebSocketClient c = client(sink, "BTCUSDT");

        c.onMessage("{\"result\":null,\"id\":1}");
        c.onMessage("");
        c.onMessage((String) null);

        assertThat(sink.get()).isNull();
    }

    @Test
    void missingExchangeTimeIsExplicitlyReceivedTime() {
        AtomicReference<DepthEvent> sink = new AtomicReference<>();
        client(sink, "BTCUSDT").onMessage("""
                {"lastUpdateId":1,"bids":[["100","1"]],"asks":[["101","1"]]}
                """);
        var payload = new ObjectMapper().valueToTree(sink.get());
        assertThat(payload.path("eventTimeSource").asText()).isEqualTo("RECEIVED");
        assertThat(payload.path("eventTime").asLong()).isEqualTo(payload.path("ingestTime").asLong());
    }

    @Test
    void invalidLevelsAndTimestampCannotBeSilentlyRepaired() {
        for (String fragment : List.of(
                "\"E\":true,", "\"E\":1.5,", "\"E\":-1,",
                "\"bids\":[[\"bad\",\"1\"],[\"100\",\"1\"]],",
                "\"bids\":[[\"100\",\"-1\"],[\"99\",\"1\"]],")) {
            AtomicReference<DepthEvent> sink = new AtomicReference<>();
            String bids = fragment.contains("bids") ? "" : "\"bids\":[[\"100\",\"1\"]],";
            client(sink, "BTCUSDT").onMessage("{" + fragment + bids
                    + "\"lastUpdateId\":1,\"asks\":[[\"101\",\"1\"]]}");
            assertThat(sink.get()).as(fragment).isNull();
        }
    }
}
