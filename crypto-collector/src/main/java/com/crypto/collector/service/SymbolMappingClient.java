package com.crypto.collector.service;

import com.crypto.collector.config.SymbolMappingProperties;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PostConstruct;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 交易所符号映射客户端
 */
@Slf4j
@Service
public class SymbolMappingClient {
    private static final long TOKEN_REFRESH_SKEW_MS = 60_000L;

    private final SymbolMappingProperties properties;
    private final RestTemplate restTemplate;

    private volatile Map<String, Map<String, String>> mappingByExchange = new HashMap<>();
    private volatile Map<String, List<String>> symbolsByExchange = new HashMap<>();
    private volatile String accessToken;
    private volatile long accessTokenExpiresAtMs;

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
            std = exchangeMap.get(sourceSymbol.toUpperCase());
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
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.getConnectTimeoutMs());
        factory.setReadTimeout(properties.getReadTimeoutMs());
        return new RestTemplate(factory);
    }

    private String fetchMappingsJson() {
        if (!authEnabled()) {
            return restTemplate.getForObject(properties.getApiUrl(), String.class);
        }
        try {
            return fetchMappingsJsonWithToken(false);
        } catch (HttpClientErrorException.Unauthorized ex) {
            accessToken = null;
            accessTokenExpiresAtMs = 0L;
            return fetchMappingsJsonWithToken(true);
        }
    }

    private String fetchMappingsJsonWithToken(boolean forceRefresh) {
        HttpHeaders headers = new HttpHeaders();
        String token = resolveAccessToken(forceRefresh);
        if (!token.isBlank()) {
            headers.setBearerAuth(token);
        }
        ResponseEntity<String> response = restTemplate.exchange(
                properties.getApiUrl(),
                HttpMethod.GET,
                new HttpEntity<>(headers),
                String.class);
        return response.getBody();
    }

    private String resolveAccessToken(boolean forceRefresh) {
        long now = System.currentTimeMillis();
        String token = accessToken;
        if (!forceRefresh
                && token != null
                && !token.isBlank()
                && accessTokenExpiresAtMs - TOKEN_REFRESH_SKEW_MS > now) {
            return token;
        }
        synchronized (this) {
            now = System.currentTimeMillis();
            token = accessToken;
            if (!forceRefresh
                    && token != null
                    && !token.isBlank()
                    && accessTokenExpiresAtMs - TOKEN_REFRESH_SKEW_MS > now) {
                return token;
            }
            Map<String, Object> payload = login();
            Object data = payload.get("data");
            if (!(data instanceof Map<?, ?> dataMap)) {
                return "";
            }
            String nextToken = safe(dataMap.get("accessToken"));
            long expiresInSeconds = toLong(dataMap.get("expiresIn"), 300L);
            accessToken = nextToken;
            accessTokenExpiresAtMs = now + Math.max(60L, expiresInSeconds) * 1_000L;
            return nextToken;
        }
    }

    private Map<String, Object> login() {
        Map<String, String> request = new LinkedHashMap<>();
        request.put("username", properties.getAuthUsername());
        request.put("password", properties.getAuthPassword());

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> response = restTemplate.exchange(
                properties.getAuthUrl(),
                HttpMethod.POST,
                new HttpEntity<>(request, headers),
                String.class);
        String body = response.getBody();
        return body == null || body.isBlank() ? Map.of() : JsonUtil.fromJsonToMap(body);
    }

    private boolean authEnabled() {
        return !safe(properties.getAuthUsername()).isBlank()
                && !safe(properties.getAuthPassword()).isBlank()
                && !safe(properties.getAuthUrl()).isBlank();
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

    private long toLong(Object value, long fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(value.toString());
        } catch (Exception e) {
            return fallback;
        }
    }
}
