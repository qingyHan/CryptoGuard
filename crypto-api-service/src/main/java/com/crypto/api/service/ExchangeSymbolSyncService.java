package com.crypto.api.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.entity.InstrumentDim;
import com.crypto.api.repository.InstrumentDimMapper;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 交易所交易对目录同步服务
 */
@Slf4j
@Service
public class ExchangeSymbolSyncService {

    private static final List<String> DEFAULT_EXCHANGES = List.of("okx", "binance", "bybit");
    private static final List<String> BINANCE_EXCHANGE_INFO_ENDPOINTS = List.of(
            "https://api.binance.com/api/v3/exchangeInfo",
            "https://api.binance.us/api/v3/exchangeInfo",
            "https://data-api.binance.vision/api/v3/exchangeInfo");

    private final InstrumentDimMapper instrumentDimMapper;
    private final HttpClient httpClient;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public ExchangeSymbolSyncService(InstrumentDimMapper instrumentDimMapper) {
        this.instrumentDimMapper = instrumentDimMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .build();
    }

    @Transactional
    public Map<String, Object> sync(AdminSyncOptions options) {
        List<String> exchanges = normalizeExchanges(options == null ? null : options.exchanges());
        Set<String> quoteWhitelist = normalizeQuotes(options == null ? null : options.quoteCurrencies());
        int limit = normalizeLimit(options == null ? null : options.limit());

        int totalInserted = 0;
        int totalUpdated = 0;
        int totalSkipped = 0;
        int totalInvalid = 0;
        Map<String, Object> perExchange = new LinkedHashMap<>();

        for (String exchange : exchanges) {
            ExchangeSyncStats stats = new ExchangeSyncStats();
            try {
                List<InstrumentSeed> seeds = fetchSeeds(exchange, limit, quoteWhitelist);
                for (InstrumentSeed seed : seeds) {
                    if (seed.stdSymbol() == null || seed.stdSymbol().isBlank()) {
                        stats.invalid++;
                        continue;
                    }
                    UpsertResult result = upsert(seed);
                    switch (result) {
                        case INSERTED -> stats.inserted++;
                        case UPDATED -> stats.updated++;
                        case SKIPPED -> stats.skipped++;
                        default -> stats.invalid++;
                    }
                }
                stats.total = seeds.size();
            } catch (Exception ex) {
                stats.error = ex.getMessage();
                log.warn("sync exchange failed: exchange={}, err={}", exchange, ex.getMessage());
            }
            totalInserted += stats.inserted;
            totalUpdated += stats.updated;
            totalSkipped += stats.skipped;
            totalInvalid += stats.invalid;
            perExchange.put(exchange, stats.toMap());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exchanges", exchanges);
        result.put("inserted", totalInserted);
        result.put("updated", totalUpdated);
        result.put("skipped", totalSkipped);
        result.put("invalid", totalInvalid);
        result.put("detail", perExchange);
        result.put("timestamp", System.currentTimeMillis());
        return result;
    }

    private List<String> normalizeExchanges(List<String> exchanges) {
        if (exchanges == null || exchanges.isEmpty()) {
            return DEFAULT_EXCHANGES;
        }
        List<String> result = new ArrayList<>();
        for (String exchange : exchanges) {
            if (exchange == null || exchange.isBlank()) {
                continue;
            }
            String normalized = exchange.trim().toLowerCase(Locale.ROOT);
            if (DEFAULT_EXCHANGES.contains(normalized) && !result.contains(normalized)) {
                result.add(normalized);
            }
        }
        return result.isEmpty() ? DEFAULT_EXCHANGES : result;
    }

    private Set<String> normalizeQuotes(List<String> quoteCurrencies) {
        Set<String> result = new LinkedHashSet<>();
        if (quoteCurrencies == null) {
            return result;
        }
        for (String quote : quoteCurrencies) {
            if (quote == null || quote.isBlank()) {
                continue;
            }
            result.add(quote.trim().toUpperCase(Locale.ROOT));
        }
        return result;
    }

    private int normalizeLimit(Integer limit) {
        if (limit == null) {
            return 1500;
        }
        if (limit < 1) {
            return 1;
        }
        return Math.min(limit, 5000);
    }

    private List<InstrumentSeed> fetchSeeds(String exchange, int limit, Set<String> quoteWhitelist) {
        return switch (exchange) {
            case "okx" -> fetchOkx(limit, quoteWhitelist);
            case "binance" -> fetchBinance(limit, quoteWhitelist);
            case "bybit" -> fetchBybit(limit, quoteWhitelist);
            default -> List.of();
        };
    }

    private List<InstrumentSeed> fetchOkx(int limit, Set<String> quoteWhitelist) {
        String url = "https://www.okx.com/api/v5/public/instruments?instType=SPOT";
        JsonNode json = getJson(url);
        JsonNode data = json.path("data");
        if (!data.isArray()) {
            return List.of();
        }
        List<InstrumentSeed> seeds = new ArrayList<>();
        for (JsonNode row : data) {
            if (seeds.size() >= limit) break;
            String sourceSymbol = nodeText(row, "instId");
            String base = normalizeCurrency(nodeText(row, "baseCcy"));
            String quote = normalizeCurrency(nodeText(row, "quoteCcy"));
            if (!allowQuote(quote, quoteWhitelist)) {
                continue;
            }
            String stdSymbol = toStdSymbol(base, quote);
            int status = "live".equalsIgnoreCase(nodeText(row, "state")) ? 1 : 0;
            seeds.add(new InstrumentSeed("okx", sourceSymbol, stdSymbol, base, quote, status));
        }
        return seeds;
    }

    private List<InstrumentSeed> fetchBinance(int limit, Set<String> quoteWhitelist) {
        Map<String, InstrumentSeed> merged = new LinkedHashMap<>();
        List<String> successEndpoints = new ArrayList<>();
        List<String> failedEndpoints = new ArrayList<>();

        for (String url : BINANCE_EXCHANGE_INFO_ENDPOINTS) {
            try {
                JsonNode json = getJson(url);
                JsonNode data = json.path("symbols");
                if (!data.isArray() || data.isEmpty()) {
                    failedEndpoints.add(url + "(empty)");
                    continue;
                }
                int before = merged.size();
                mergeBinanceSeeds(data, quoteWhitelist, merged);
                int delta = merged.size() - before;
                successEndpoints.add(url + "(+" + delta + ")");
            } catch (Exception ex) {
                failedEndpoints.add(url + "(" + abbreviate(ex.getMessage()) + ")");
                log.warn("Binance symbol sync endpoint failed: url={}, err={}", url, ex.getMessage());
            }
        }

        if (merged.isEmpty()) {
            throw new IllegalStateException("all Binance exchangeInfo endpoints failed: " + failedEndpoints);
        }

        List<InstrumentSeed> seeds = new ArrayList<>(merged.values());
        seeds.sort(Comparator
                .comparing((InstrumentSeed item) -> item.stdSymbol() == null ? "" : item.stdSymbol())
                .thenComparing(item -> item.sourceSymbol() == null ? "" : item.sourceSymbol()));
        if (seeds.size() > limit) {
            seeds = new ArrayList<>(seeds.subList(0, limit));
        }
        log.info("Binance symbol sync merged symbols: total={}, successEndpoints={}, failedEndpoints={}",
                seeds.size(),
                successEndpoints,
                failedEndpoints);
        return seeds;
    }

    private void mergeBinanceSeeds(JsonNode data, Set<String> quoteWhitelist, Map<String, InstrumentSeed> merged) {
        for (JsonNode row : data) {
            if (row == null || row.isNull()) {
                continue;
            }
            String sourceSymbol = nodeText(row, "symbol");
            if (sourceSymbol == null || sourceSymbol.isBlank()) {
                continue;
            }
            String base = normalizeCurrency(nodeText(row, "baseAsset"));
            String quote = normalizeCurrency(nodeText(row, "quoteAsset"));
            if (!allowQuote(quote, quoteWhitelist)) {
                continue;
            }
            String stdSymbol = toStdSymbol(base, quote);
            int status = "TRADING".equalsIgnoreCase(nodeText(row, "status")) ? 1 : 0;
            InstrumentSeed incoming = new InstrumentSeed("binance", sourceSymbol, stdSymbol, base, quote, status);
            InstrumentSeed existed = merged.get(sourceSymbol);
            if (existed == null) {
                merged.put(sourceSymbol, incoming);
                continue;
            }
            merged.put(sourceSymbol, mergeBinanceSeed(existed, incoming));
        }
    }

    private InstrumentSeed mergeBinanceSeed(InstrumentSeed existing, InstrumentSeed incoming) {
        int status = (safeInt(existing.status()) > 0 || safeInt(incoming.status()) > 0) ? 1 : 0;
        String stdSymbol = firstNonBlank(existing.stdSymbol(), incoming.stdSymbol());
        String baseCurrency = firstNonBlank(existing.baseCurrency(), incoming.baseCurrency());
        String quoteCurrency = firstNonBlank(existing.quoteCurrency(), incoming.quoteCurrency());
        return new InstrumentSeed("binance", existing.sourceSymbol(), stdSymbol, baseCurrency, quoteCurrency, status);
    }

    private List<InstrumentSeed> fetchBybit(int limit, Set<String> quoteWhitelist) {
        String url = "https://api.bybit.com/v5/market/instruments-info?category=spot";
        JsonNode json = getJson(url);
        JsonNode data = json.path("result").path("list");
        if (!data.isArray()) {
            return List.of();
        }
        List<InstrumentSeed> seeds = new ArrayList<>();
        for (JsonNode row : data) {
            if (seeds.size() >= limit) break;
            String sourceSymbol = nodeText(row, "symbol");
            String base = normalizeCurrency(nodeText(row, "baseCoin"));
            String quote = normalizeCurrency(nodeText(row, "quoteCoin"));
            if (!allowQuote(quote, quoteWhitelist)) {
                continue;
            }
            String stdSymbol = toStdSymbol(base, quote);
            int status = "Trading".equalsIgnoreCase(nodeText(row, "status")) ? 1 : 0;
            seeds.add(new InstrumentSeed("bybit", sourceSymbol, stdSymbol, base, quote, status));
        }
        return seeds;
    }

    protected JsonNode getJson(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("http status " + response.statusCode());
            }
            JsonNode json = MAPPER.readTree(response.body());
            if (json == null || json.isNull() || json.isMissingNode()) {
                throw new IllegalStateException("empty response");
            }
            return json;
        } catch (Exception ex) {
            throw new IllegalStateException("request failed: " + url + ", " + ex.getMessage(), ex);
        }
    }

    private static String nodeText(JsonNode node, String field) {
        if (node == null) return null;
        JsonNode v = node.path(field);
        return v.isNull() || v.isMissingNode() ? null : v.asText();
    }

    private UpsertResult upsert(InstrumentSeed seed) {
        if (seed.sourceSymbol() == null || seed.sourceSymbol().isBlank()) {
            return UpsertResult.INVALID;
        }
        LambdaQueryWrapper<InstrumentDim> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(InstrumentDim::getExchange, seed.exchange())
                .eq(InstrumentDim::getSourceSymbol, seed.sourceSymbol())
                .last("LIMIT 1");
        InstrumentDim existed = instrumentDimMapper.selectOne(wrapper);
        LocalDateTime now = DateTimeUtil.nowUtc();
        if (existed == null) {
            InstrumentDim insert = InstrumentDim.builder()
                    .exchange(seed.exchange())
                    .sourceSymbol(seed.sourceSymbol())
                    .stdSymbol(seed.stdSymbol())
                    .baseCurrency(seed.baseCurrency())
                    .quoteCurrency(seed.quoteCurrency())
                    .status(seed.status())
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
            instrumentDimMapper.insert(insert);
            return UpsertResult.INSERTED;
        }

        boolean changed = false;
        if (!safeEquals(existed.getStdSymbol(), seed.stdSymbol())) {
            existed.setStdSymbol(seed.stdSymbol());
            changed = true;
        }
        if (!safeEquals(existed.getBaseCurrency(), seed.baseCurrency())) {
            existed.setBaseCurrency(seed.baseCurrency());
            changed = true;
        }
        if (!safeEquals(existed.getQuoteCurrency(), seed.quoteCurrency())) {
            existed.setQuoteCurrency(seed.quoteCurrency());
            changed = true;
        }
        if (!safeEquals(existed.getStatus(), seed.status())) {
            existed.setStatus(seed.status());
            changed = true;
        }
        if (!changed) {
            return UpsertResult.SKIPPED;
        }
        existed.setUpdatedAt(now);
        instrumentDimMapper.updateById(existed);
        return UpsertResult.UPDATED;
    }

    private boolean allowQuote(String quote, Set<String> quoteWhitelist) {
        if (quote == null || quote.isBlank()) {
            return false;
        }
        return quoteWhitelist == null || quoteWhitelist.isEmpty() || quoteWhitelist.contains(quote);
    }

    private String normalizeCurrency(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim().toUpperCase(Locale.ROOT).replace("-", "").replace("_", "");
    }

    private String toStdSymbol(String base, String quote) {
        if (base == null || base.isBlank() || quote == null || quote.isBlank()) {
            return null;
        }
        return base + "-" + quote;
    }

    private boolean safeEquals(Object a, Object b) {
        if (a == null && b == null) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return a.equals(b);
    }

    private int safeInt(Integer value) {
        return value == null ? 0 : value;
    }

    private String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return (second == null || second.isBlank()) ? null : second;
    }

    private String abbreviate(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        if (value.length() <= 160) {
            return value;
        }
        return value.substring(0, 160) + "...";
    }

    public record AdminSyncOptions(List<String> exchanges, List<String> quoteCurrencies, Integer limit) {
    }

    private record InstrumentSeed(String exchange, String sourceSymbol, String stdSymbol, String baseCurrency,
            String quoteCurrency, Integer status) {
    }

    private enum UpsertResult {
        INSERTED,
        UPDATED,
        SKIPPED,
        INVALID
    }

    private static final class ExchangeSyncStats {
        private int total;
        private int inserted;
        private int updated;
        private int skipped;
        private int invalid;
        private String error;

        private Map<String, Object> toMap() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("total", total);
            data.put("inserted", inserted);
            data.put("updated", updated);
            data.put("skipped", skipped);
            data.put("invalid", invalid);
            data.put("error", error == null ? "" : error);
            return data;
        }
    }
}
