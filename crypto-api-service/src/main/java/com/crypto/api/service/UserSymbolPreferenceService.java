package com.crypto.api.service;

import com.crypto.api.exception.BusinessException;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.entity.UserSymbolPreference;
import com.crypto.api.repository.UserSymbolPreferenceMapper;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.extern.slf4j.Slf4j;

/**
 * 用户交易对偏好服务
 */
@Slf4j
@Service
public class UserSymbolPreferenceService {

    private static final int MAX_SELECTABLE = 20;
    private static final List<String> PRIORITY_SYMBOLS = List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT");

    private final UserSymbolPreferenceMapper userSymbolPreferenceMapper;
    private final SymbolConfigService symbolConfigService;

    public UserSymbolPreferenceService(UserSymbolPreferenceMapper userSymbolPreferenceMapper,
            SymbolConfigService symbolConfigService) {
        this.userSymbolPreferenceMapper = userSymbolPreferenceMapper;
        this.symbolConfigService = symbolConfigService;
    }

    public Map<String, Object> getUserSymbolPreferenceView(Long tenantId, Long userId) {
        List<SymbolConfig> availableConfigs = loadAvailableConfigs();
        List<String> availableSymbols = availableConfigs.stream()
                .map(SymbolConfig::getSymbol)
                .collect(Collectors.toList());
        Set<String> availableSet = new LinkedHashSet<>(availableSymbols);

        List<String> selectedSymbols = loadSelectedSymbols(tenantId, userId).stream()
                .filter(availableSet::contains)
                .collect(Collectors.toList());
        if (selectedSymbols.isEmpty()) {
            selectedSymbols = defaultSymbols(availableSymbols);
        }

        List<Map<String, Object>> available = availableConfigs.stream().map(config -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("symbol", config.getSymbol());
            row.put("displayName",
                    config.getDisplayName() == null || config.getDisplayName().isBlank()
                            ? config.getSymbol()
                            : config.getDisplayName());
            row.put("baseCurrency", config.getBaseCurrency());
            row.put("quoteCurrency", config.getQuoteCurrency());
            return row;
        }).collect(Collectors.toList());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("selectedSymbols", selectedSymbols);
        payload.put("availableSymbols", available);
        payload.put("maxSelectable", MAX_SELECTABLE);
        payload.put("updatedAt", System.currentTimeMillis());
        return payload;
    }

    @Transactional
    public List<String> replaceUserSymbols(Long tenantId, Long userId, List<String> symbols) {
        List<SymbolConfig> availableConfigs = loadAvailableConfigs();
        Set<String> availableSet = availableConfigs.stream()
                .map(SymbolConfig::getSymbol)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        List<String> normalized = normalizeSymbols(symbols);
        if (normalized.size() > MAX_SELECTABLE) {
            throw BusinessException.badRequest("最多可选择 " + MAX_SELECTABLE + " 个交易对");
        }

        List<String> invalid = normalized.stream()
                .filter(symbol -> !availableSet.contains(symbol))
                .toList();
        if (!invalid.isEmpty()) {
            throw BusinessException.badRequest("包含无效交易对: " + String.join(", ", invalid));
        }

        LambdaUpdateWrapper<UserSymbolPreference> deleteWrapper = new LambdaUpdateWrapper<>();
        deleteWrapper.eq(UserSymbolPreference::getTenantId, tenantId)
                .eq(UserSymbolPreference::getUserId, userId);
        userSymbolPreferenceMapper.delete(deleteWrapper);

        LocalDateTime now = DateTimeUtil.nowUtc();
        for (int i = 0; i < normalized.size(); i++) {
            UserSymbolPreference entity = UserSymbolPreference.builder()
                    .tenantId(tenantId)
                    .userId(userId)
                    .symbol(normalized.get(i))
                    .sortOrder(i)
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
            userSymbolPreferenceMapper.insert(entity);
        }

        if (normalized.isEmpty()) {
            return defaultSymbols(new ArrayList<>(availableSet));
        }
        return normalized;
    }

    public List<String> normalizeSymbols(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String raw : symbols) {
            String normalized = normalizeSymbol(raw);
            if (normalized != null) {
                unique.add(normalized);
            }
        }
        return new ArrayList<>(unique);
    }

    /**
     * 用户自定义添加交易对（自动校验与入池）
     */
    @Transactional
    public Map<String, Object> addCustomSymbol(Long tenantId, Long userId, String rawSymbol, String quoteCurrency) {
        String normalizedSymbol = symbolConfigService.ensureCollectableSymbol(rawSymbol, quoteCurrency);
        List<String> selected = new ArrayList<>(loadSelectedSymbols(tenantId, userId));
        if (selected.contains(normalizedSymbol)) {
            return Map.of(
                    "addedSymbol", normalizedSymbol,
                    "selectedSymbols", selected,
                    "maxSelectable", MAX_SELECTABLE,
                    "alreadySelected", true);
        }
        if (selected.size() >= MAX_SELECTABLE) {
            throw BusinessException.badRequest("最多可选择 " + MAX_SELECTABLE + " 个交易对");
        }

        UserSymbolPreference entity = UserSymbolPreference.builder()
                .tenantId(tenantId)
                .userId(userId)
                .symbol(normalizedSymbol)
                .sortOrder(selected.size())
                .createdAt(DateTimeUtil.nowUtc())
                .updatedAt(DateTimeUtil.nowUtc())
                .build();
        userSymbolPreferenceMapper.insert(entity);

        selected.add(normalizedSymbol);
        return Map.of(
                "addedSymbol", normalizedSymbol,
                "selectedSymbols", selected,
                "maxSelectable", MAX_SELECTABLE,
                "alreadySelected", false);
    }

    private List<String> loadSelectedSymbols(Long tenantId, Long userId) {
        QueryWrapper<UserSymbolPreference> wrapper = new QueryWrapper<>();
        wrapper.eq("tenant_id", tenantId)
                .eq("user_id", userId)
                .orderByAsc("sort_order", "id");
        return userSymbolPreferenceMapper.selectList(wrapper).stream()
                .map(UserSymbolPreference::getSymbol)
                .toList();
    }

    private List<SymbolConfig> loadAvailableConfigs() {
        List<SymbolConfig> configs = new ArrayList<>(symbolConfigService.getCollectableSymbols());
        configs.sort(Comparator
                .comparingInt((SymbolConfig config) -> priority(config.getSymbol()))
                .thenComparing(SymbolConfig::getSymbol));
        return configs;
    }

    private List<String> defaultSymbols(List<String> availableSymbols) {
        if (availableSymbols == null || availableSymbols.isEmpty()) {
            return List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT");
        }
        List<String> selected = new ArrayList<>();
        for (String priority : PRIORITY_SYMBOLS) {
            if (availableSymbols.contains(priority)) {
                selected.add(priority);
            }
        }
        if (selected.isEmpty()) {
            int count = Math.min(4, availableSymbols.size());
            for (int i = 0; i < count; i++) {
                selected.add(availableSymbols.get(i));
            }
        }
        return selected;
    }

    private int priority(String symbol) {
        int idx = PRIORITY_SYMBOLS.indexOf(symbol);
        return idx < 0 ? Integer.MAX_VALUE : idx;
    }

    private String normalizeSymbol(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('_', '-').replace('/', '-').replace(" ", "");
        if (!normalized.contains("-")) {
            if (normalized.endsWith("USDT") && normalized.length() > 4) {
                normalized = normalized.substring(0, normalized.length() - 4) + "-USDT";
            } else {
                List<String> knownQuotes = loadKnownQuoteCurrencies();
                for (String quote : knownQuotes) {
                    if (normalized.endsWith(quote) && normalized.length() > quote.length()) {
                        normalized = normalized.substring(0, normalized.length() - quote.length()) + "-" + quote;
                        break;
                    }
                }
            }
        }
        if (normalized.length() > 32) {
            return null;
        }
        return normalized;
    }

    private List<String> loadKnownQuoteCurrencies() {
        List<String> defaults = List.of("USDT", "USDC", "BTC", "ETH");
        try {
            List<Map<String, Object>> rows = symbolConfigService.getSupportedQuoteCurrencies(true);
            if (rows == null || rows.isEmpty()) {
                return defaults;
            }
            LinkedHashSet<String> quotes = new LinkedHashSet<>();
            for (Map<String, Object> row : rows) {
                if (row == null) {
                    continue;
                }
                Object rawQuote = row.get("quoteCurrency");
                if (rawQuote == null) {
                    continue;
                }
                String quote = String.valueOf(rawQuote).trim().toUpperCase(Locale.ROOT);
                if (!quote.isBlank()) {
                    quotes.add(quote);
                }
            }
            if (quotes.isEmpty()) {
                return defaults;
            }
            for (String quote : defaults) {
                quotes.add(quote);
            }
            return quotes.stream()
                    .sorted((a, b) -> Integer.compare(b.length(), a.length()))
                    .toList();
        } catch (Exception ex) {
            log.warn("获取报价币种失败, 返回默认值: {}", ex.getMessage());
            return defaults;
        }
    }
}
