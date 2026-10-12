package com.crypto.collector.service;

import com.crypto.collector.config.SymbolMappingProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SymbolMappingClientTest {

    @Test
    void refreshShouldUseInternalTokenAndLoadListContract() throws Exception {
        AtomicReference<String> token = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/api/internal/symbol-mappings", exchange -> {
            token.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            byte[] response = ("{\"code\":200,\"data\":[{"
                    + "\"exchange\":\"OKX\",\"sourceSymbol\":\"BTC-USDT\","
                    + "\"stdSymbol\":\"BTC-USDT\",\"status\":1}]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        try {
            SymbolMappingProperties properties = new SymbolMappingProperties();
            properties.setApiUrl("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/api/internal/symbol-mappings");
            properties.setAuthToken("service-token");
            SymbolMappingClient client = new SymbolMappingClient(properties);

            client.refreshMappings();

            assertEquals("service-token", token.get());
            assertEquals("BTC-USDT", client.mapStdSymbol("OKX", "BTC-USDT"));
            assertEquals(java.util.List.of("BTC-USDT"), client.getSourceSymbols("OKX"));
        } finally {
            server.stop(0);
        }
    }
}
