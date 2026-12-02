package com.crypto.collector.service;

import com.crypto.collector.config.SymbolMappingProperties;
import com.crypto.common.utils.JsonUtil;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 交易所符号映射客户端
 */
@Slf4j
@Service
public class SymbolMappingClient {
    private final SymbolMappingProperties properties;
    private final RestTemplate restTemplate;

    private volatile Map<String, Map<String, String>> mappingByExchange = new HashMap<>();
    private volatile Map<String, List<String>> symbolsByExchange = new HashMap<>();

    public SymbolMappingClient(SymbolMappingProperties properties) {
        this.properties = properties;
        this.restTemplate = buildRestTemplate();
    }

    @PostConstruct
    public void init() {
        refreshMappings();
    }

    @Scheduled(fixedDelayString = "${symbol-mapping.refresh-interval-ms:60000}")
    public void refreshMappings() {
        if (!properties.isEnabled()) {
            return;
        }
        try {
            String json = fetchMappingsJson();
            if (json == null || json.isBlank()) {
                return;
            }
            Map<String, Object> root = JsonUtil.fromJsonToMap(json);
            if (root == null || root.isEmpty()) {
                return;
            }
            Object data = root.get("data");
            if (!(data instanceof List<?> list)) {
                return;
            }
            Map<String, Map<String, String>> exchangeMap = new HashMap<>();
            Map<String, List<String>> exchangeSymbols = new HashMap<>();
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> map)) {
                    continue;
                }
                String exchange = safe(map.get("exchange"));
                String sourceSymbol = safe(map.get("sourceSymbol"));
                String stdSymbol = safe(map.get("stdSymbol"));
                Integer status = toInt(map.get("status"));
                if (exchange.isBlank() || sourceSymbol.isBlank() || stdSymbol.isBlank()) {
                    continue;
                }
                if (status != null && status == 0) {
                    continue;
                }
                exchangeMap.computeIfAbsent(exchange, k -> new HashMap<>()).put(sourceSymbol, stdSymbol);
                exchangeSymbols.computeIfAbsent(exchange, k -> new ArrayList<>()).add(sourceSymbol);
            }
            mappingByExchange = exchangeMap;
            symbolsByExchange = exchangeSymbols;
        } catch (Exception ex) {
            log.warn("Symbol mapping refresh failed: {}", ex.getMessage());
        }
    }

    public List<String> getSourceSymbols(String exchange) {
        if (!properties.isEnabled()) {
            return Collections.emptyList();
        }
        List<String> symbols = symbolsByExchange.getOrDefault(exchange, List.of());
        return symbols == null ? List.of() : symbols;
    }

    public String mapStdSymbol(String exchange, String sourceSymbol) {
        if (!properties.isEnabled()) {
            return null;
        }
        if (exchange == null || sourceSymbol == null) {
            return null;
        }
        Map<String, String> exchangeMap = mappingByExchange.get(exchange);
        if (exchangeMap == null) {
            return null;
        }
        String std = exchangeMap.get(sourceSymbol);
        if (std == null) {
            std = exchangeMap.get(sourceSymbol.toUpperCase(Locale.ROOT));
        }
        return std;
    }

    public List<String> getStdSymbols() {
        if (!properties.isEnabled()) {
            return Collections.emptyList();
        }
        Set<String> symbols = new LinkedHashSet<>();
        for (Map<String, String> exchangeMapping : mappingByExchange.values()) {
            if (exchangeMapping == null || exchangeMapping.isEmpty()) {
                continue;
            }
            for (String stdSymbol : exchangeMapping.values()) {
                if (stdSymbol != null && !stdSymbol.isBlank()) {
                    symbols.add(stdSymbol.trim());
                }
            }
        }
        return List.copyOf(symbols);
    }

    private RestTemplate buildRestTemplate() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.getConnectTimeoutMs());
        factory.setReadTimeout(properties.getReadTimeoutMs());
        return new RestTemplate(factory);
    }

    private String fetchMappingsJson() {
        String token = safe(properties.getAuthToken());
        if (token.isBlank()) {
            throw new IllegalStateException("symbol-mapping.auth-token must be configured");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Internal-Token", token);
        ResponseEntity<String> response = restTemplate.exchange(
                properties.getApiUrl(),
                HttpMethod.GET,
                new HttpEntity<>(headers),
                String.class);
        return response.getBody();
    }

    private String safe(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private Integer toInt(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(value.toString());
        } catch (Exception e) {
            return null;
        }
    }

}
