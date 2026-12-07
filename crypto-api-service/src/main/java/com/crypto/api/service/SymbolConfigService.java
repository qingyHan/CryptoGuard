package com.crypto.api.service;

import com.crypto.api.exception.BusinessException;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.crypto.api.dto.SymbolConfigWriteRequest;
import com.crypto.api.entity.InstrumentDim;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.repository.InstrumentDimMapper;
import com.crypto.api.repository.SymbolConfigMapper;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 交易对配置服务
 * 提供交易对的CRUD操作
 */
@Service
@Slf4j
public class SymbolConfigService {

    @Autowired
    private SymbolConfigMapper symbolConfigMapper;
    @Autowired
    private InstrumentDimMapper instrumentDimMapper;

    private static final List<String> PRIORITY_SYMBOLS = List.of("BTC-USDT", "ETH-USDT", "BNB-USDT", "SOL-USDT");
    private static final Pattern SYMBOL_PATTERN = Pattern.compile("^[A-Z0-9]{1,16}-[A-Z0-9]{2,12}$");

    /**
     * 查询所有启用的交易对
     */
    public List<SymbolConfig> getAllActiveSymbols() {
        LambdaQueryWrapper<SymbolConfig> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SymbolConfig::getIsActive, true)
                .orderByAsc(SymbolConfig::getSymbol);
        return symbolConfigMapper.selectList(wrapper);
    }

    /**
     * 分页查询交易对
     */
    public Page<SymbolConfig> querySymbolConfigs(Long current, Long size, String symbol, Boolean isActive) {
        Page<SymbolConfig> page = new Page<>(current, size);
        LambdaQueryWrapper<SymbolConfig> wrapper = new LambdaQueryWrapper<>();

        if (symbol != null && !symbol.isEmpty()) {
            wrapper.like(SymbolConfig::getSymbol, symbol);
        }
        if (isActive != null) {
            wrapper.eq(SymbolConfig::getIsActive, isActive);
        }
        wrapper.orderByDesc(SymbolConfig::getCreatedAt);

        return symbolConfigMapper.selectPage(page, wrapper);
    }

    /**
     * 根据ID获取交易对配置
     */
    public SymbolConfig getById(Long id) {
        return symbolConfigMapper.selectById(id);
    }

    /**
     * 根据symbol获取交易对配置
     */
    public SymbolConfig getBySymbol(String symbol) {
        LambdaQueryWrapper<SymbolConfig> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SymbolConfig::getSymbol, symbol);
        return symbolConfigMapper.selectOne(wrapper);
    }

    /**
     * 新增交易对配置
     */
    @Transactional
    public boolean addSymbolConfig(SymbolConfigWriteRequest request) {
        if (request == null) {
            return false;
        }
        SymbolConfig config = new SymbolConfig();
        applyWriteRequest(config, request);
        sanitizeAndFillSymbolConfig(config);
        if (config.getSymbol() == null || config.getBaseCurrency() == null || config.getQuoteCurrency() == null) {
            log.warn("Invalid symbol config payload: {}", config);
            return false;
        }

        // 检查是否已存在
        SymbolConfig existing = getBySymbol(config.getSymbol());
        if (existing != null) {
            log.warn("Symbol {} already exists", config.getSymbol());
            return false;
        }

        config.setCreatedAt(DateTimeUtil.nowUtc());
        config.setUpdatedAt(DateTimeUtil.nowUtc());

        // 默认值设置
        if (config.getIsActive() == null) {
            config.setIsActive(true);
        }
        if (config.getCollectEnabled() == null) {
            config.setCollectEnabled(true);
        }
        if (config.getPricePrecision() == null) {
            config.setPricePrecision(2);
        }

        int result = symbolConfigMapper.insert(config);
        log.info("Added symbol config: {}, result: {}", config.getSymbol(), result);
        return result > 0;
    }

    /**
     * 更新交易对配置
     */
    @Transactional
    public boolean updateSymbolConfig(Long id, SymbolConfigWriteRequest request) {
        if (id == null) {
            log.warn("Symbol config ID is null");
            return false;
        }
        if (request == null) {
            return false;
        }

        SymbolConfig existing = symbolConfigMapper.selectById(id);
        if (existing == null) {
            log.warn("Symbol config not found: {}", id);
            return false;
        }

        applyWriteRequest(existing, request);
        sanitizeAndFillSymbolConfig(existing);
        existing.setUpdatedAt(DateTimeUtil.nowUtc());
        int result = symbolConfigMapper.updateById(existing);
        log.info("Updated symbol config: {}, result: {}", existing.getSymbol(), result);
        return result > 0;
    }

    /**
     * 删除交易对配置
     */
    @Transactional
    public boolean deleteSymbolConfig(Long id) {
        int result = symbolConfigMapper.deleteById(id);
        log.info("Deleted symbol config ID: {}, result: {}", id, result);
        return result > 0;
    }

    /**
     * 启用/禁用交易对
     */
    @Transactional
    public boolean toggleSymbolStatus(Long id, boolean isActive) {
        SymbolConfig config = symbolConfigMapper.selectById(id);
        if (config == null) {
            log.warn("Symbol config not found: {}", id);
            return false;
        }

        config.setIsActive(isActive);
        config.setUpdatedAt(DateTimeUtil.nowUtc());
        int result = symbolConfigMapper.updateById(config);
        log.info("Toggled symbol {} status to {}", config.getSymbol(), isActive);
        return result > 0;
    }

    /**
     * 批量删除交易对
     */
    @Transactional
    public boolean batchDelete(List<Long> ids) {
        int result = symbolConfigMapper.deleteBatchIds(ids);
        log.info("Batch deleted {} symbol configs", result);
        return result > 0;
    }

    /**
     * 获取所有可采集的交易对列表
     */
    public List<SymbolConfig> getCollectableSymbols() {
        LambdaQueryWrapper<SymbolConfig> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SymbolConfig::getIsActive, true)
                .eq(SymbolConfig::getCollectEnabled, true)
                .orderByAsc(SymbolConfig::getSymbol);
        return symbolConfigMapper.selectList(wrapper);
    }

    /**
     * 获取候选交易对（来自 instrument_dim）
     */
    public List<Map<String, Object>> getCandidateSymbols(boolean onlyMissing) {
        return getCandidateSymbols(onlyMissing, null, null, 1, true);
    }

    /**
     * 获取候选交易对（支持筛选）
     */
    public List<Map<String, Object>> getCandidateSymbols(
            boolean onlyMissing,
            String quoteCurrency,
            String keyword,
            Integer minExchangeCount,
            Boolean enabledOnly) {
        QueryWrapper<InstrumentDim> dimWrapper = new QueryWrapper<>();
        dimWrapper.orderByAsc("std_symbol").orderByAsc("exchange");
        List<InstrumentDim> dims = instrumentDimMapper.selectList(dimWrapper);

        Set<String> existingSymbols = symbolConfigMapper.selectList(new QueryWrapper<SymbolConfig>().select("symbol")).stream()
                .map(SymbolConfig::getSymbol)
                .filter(symbol -> symbol != null && !symbol.isBlank())
                .map(symbol -> symbol.toUpperCase(Locale.ROOT))
                .collect(Collectors.toCollection(LinkedHashSet::new));

        Map<String, CandidateAggregate> aggregateMap = new LinkedHashMap<>();
        for (InstrumentDim dim : dims) {
            if (dim == null || dim.getStdSymbol() == null || dim.getStdSymbol().isBlank()) {
                continue;
            }
            String stdSymbol = normalizeSymbol(dim.getStdSymbol(), null);
            if (stdSymbol == null) {
                continue;
            }
            CandidateAggregate aggregate = aggregateMap.computeIfAbsent(stdSymbol, key -> CandidateAggregate.builder()
                    .symbol(stdSymbol)
                    .baseCurrency(dim.getBaseCurrency())
                    .quoteCurrency(dim.getQuoteCurrency())
                    .activeExchanges(new LinkedHashSet<>())
                    .allExchanges(new LinkedHashSet<>())
                    .build());
            if ((aggregate.baseCurrency == null || aggregate.baseCurrency.isBlank()) && dim.getBaseCurrency() != null) {
                aggregate.baseCurrency = dim.getBaseCurrency().toUpperCase(Locale.ROOT);
            }
            if ((aggregate.quoteCurrency == null || aggregate.quoteCurrency.isBlank()) && dim.getQuoteCurrency() != null) {
                aggregate.quoteCurrency = dim.getQuoteCurrency().toUpperCase(Locale.ROOT);
            }
            if (dim.getExchange() != null && !dim.getExchange().isBlank()) {
                String exchange = dim.getExchange().toLowerCase(Locale.ROOT);
                aggregate.allExchanges.add(exchange);
                if (dim.getStatus() != null && dim.getStatus() == 1) {
                    aggregate.activeExchanges.add(exchange);
                }
            }
        }

        String normalizedQuote = normalizeCurrency(quoteCurrency);
        String normalizedKeyword = keyword == null ? "" : keyword.trim().toUpperCase(Locale.ROOT);
        int exchangeThreshold = minExchangeCount == null ? 1 : Math.max(1, minExchangeCount);
        boolean requireEnabled = enabledOnly == null || enabledOnly;

        List<Map<String, Object>> result = new ArrayList<>();
        aggregateMap.values().stream()
                .filter(item -> !requireEnabled || !item.activeExchanges.isEmpty())
                .filter(item -> !onlyMissing || !existingSymbols.contains(item.symbol))
                .filter(item -> normalizedQuote == null || normalizedQuote.equals(item.quoteCurrency))
                .filter(item -> normalizedKeyword.isEmpty()
                        || item.symbol.contains(normalizedKeyword)
                        || (item.baseCurrency != null && item.baseCurrency.contains(normalizedKeyword))
                        || (item.quoteCurrency != null && item.quoteCurrency.contains(normalizedKeyword)))
                .filter(item -> {
                    int exchangeCount = requireEnabled ? item.activeExchanges.size() : item.allExchanges.size();
                    return exchangeCount >= exchangeThreshold;
                })
                .sorted(Comparator
                        .comparingInt((CandidateAggregate item) -> {
                            int idx = PRIORITY_SYMBOLS.indexOf(item.symbol);
                            return idx < 0 ? Integer.MAX_VALUE : idx;
                        })
                        .thenComparing(item -> item.symbol))
                .forEach(item -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("symbol", item.symbol);
                    row.put("displayName", item.symbol);
                    row.put("baseCurrency", item.baseCurrency);
                    row.put("quoteCurrency", item.quoteCurrency);
                    List<String> activeExchanges = new ArrayList<>(item.activeExchanges);
                    List<String> allExchanges = new ArrayList<>(item.allExchanges);
                    row.put("enabled", !activeExchanges.isEmpty());
                    row.put("activeExchanges", activeExchanges);
                    row.put("allExchanges", allExchanges);
                    row.put("exchanges", requireEnabled ? activeExchanges : allExchanges);
                    row.put("exchangeCount", requireEnabled ? activeExchanges.size() : allExchanges.size());
                    row.put("activeExchangeCount", activeExchanges.size());
                    row.put("totalExchangeCount", allExchanges.size());
                    result.add(row);
                });

        return result;
    }

    /**
     * 获取可用计价货币列表
     */
    public List<Map<String, Object>> getSupportedQuoteCurrencies(boolean enabledOnly) {
        QueryWrapper<InstrumentDim> wrapper = new QueryWrapper<>();
        if (enabledOnly) {
            wrapper.eq("status", 1);
        }
        List<InstrumentDim> dims = instrumentDimMapper.selectList(wrapper);
        Map<String, QuoteAggregate> aggregateMap = new LinkedHashMap<>();
        for (InstrumentDim dim : dims) {
            if (dim == null || dim.getQuoteCurrency() == null || dim.getQuoteCurrency().isBlank()) {
                continue;
            }
            String quote = normalizeCurrency(dim.getQuoteCurrency());
            if (quote == null) {
                continue;
            }
            QuoteAggregate aggregate = aggregateMap.computeIfAbsent(quote, k -> new QuoteAggregate());
            aggregate.stdSymbols.add(normalizeSymbol(dim.getStdSymbol(), quote));
            if (dim.getExchange() != null && !dim.getExchange().isBlank()) {
                aggregate.exchanges.add(dim.getExchange().toLowerCase(Locale.ROOT));
            }
        }

        return aggregateMap.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("quoteCurrency", entry.getKey());
                    row.put("symbolCount", entry.getValue().stdSymbols.stream().filter(s -> s != null && !s.isBlank()).count());
                    row.put("exchangeCount", entry.getValue().exchanges.size());
                    return row;
                })
                .toList();
    }

    /**
     * 校验候选交易对是否可添加
     */
    public SymbolValidationResult validateCandidateSymbol(String rawSymbol, String preferredQuoteCurrency) {
        String normalizedQuote = normalizeCurrency(preferredQuoteCurrency);
        String normalizedSymbol = normalizeSymbol(rawSymbol, normalizedQuote);
        if (normalizedSymbol == null) {
            return SymbolValidationResult.invalid(rawSymbol, "交易对格式无效，示例：BTC-USDT、BTCUSDC、ETHBTC");
        }

        QueryWrapper<InstrumentDim> wrapper = new QueryWrapper<>();
        wrapper.eq("std_symbol", normalizedSymbol).orderByAsc("exchange");
        List<InstrumentDim> dims = instrumentDimMapper.selectList(wrapper);
        if (dims.isEmpty()) {
            return SymbolValidationResult.invalid(normalizedSymbol, "映射中心不存在该交易对，无法保证真实数据来源");
        }

        String baseCurrency = null;
        String quoteCurrency = null;
        Set<String> activeExchanges = new LinkedHashSet<>();
        Set<String> allExchanges = new LinkedHashSet<>();
        for (InstrumentDim dim : dims) {
            if (dim.getBaseCurrency() != null && !dim.getBaseCurrency().isBlank()) {
                baseCurrency = normalizeCurrency(dim.getBaseCurrency());
            }
            if (dim.getQuoteCurrency() != null && !dim.getQuoteCurrency().isBlank()) {
                quoteCurrency = normalizeCurrency(dim.getQuoteCurrency());
            }
            if (dim.getExchange() != null && !dim.getExchange().isBlank()) {
                String exchange = dim.getExchange().toLowerCase(Locale.ROOT);
                allExchanges.add(exchange);
                if (dim.getStatus() != null && dim.getStatus() == 1) {
                    activeExchanges.add(exchange);
                }
            }
        }

        if (normalizedQuote != null && quoteCurrency != null && !normalizedQuote.equals(quoteCurrency)) {
            return SymbolValidationResult.invalid(normalizedSymbol, "交易对计价货币与输入不一致");
        }

        SymbolConfig existed = getBySymbol(normalizedSymbol);
        boolean alreadyConfigured = existed != null;
        if (activeExchanges.isEmpty()) {
            return new SymbolValidationResult(
                    false,
                    normalizedSymbol,
                    baseCurrency,
                    quoteCurrency,
                    new ArrayList<>(allExchanges),
                    allExchanges.size(),
                    alreadyConfigured,
                    "该交易对已被管理员禁用");
        }

        return new SymbolValidationResult(
                true,
                normalizedSymbol,
                baseCurrency,
                quoteCurrency,
                new ArrayList<>(activeExchanges),
                activeExchanges.size(),
                alreadyConfigured,
                alreadyConfigured ? "交易对已在管理池中，可直接选择" : "校验通过，可自动加入管理池");
    }

    /**
     * 自动确保交易对在可采集池中（用于用户自定义添加）
     */
    @Transactional
    public String ensureCollectableSymbol(String rawSymbol, String preferredQuoteCurrency) {
        SymbolValidationResult validation = validateCandidateSymbol(rawSymbol, preferredQuoteCurrency);
        if (!validation.valid()) {
            throw BusinessException.badRequest(validation.message());
        }

        SymbolConfig existing = getBySymbol(validation.symbol());
        if (existing == null) {
            SymbolConfig config = SymbolConfig.builder()
                    .symbol(validation.symbol())
                    .baseCurrency(validation.baseCurrency())
                    .quoteCurrency(validation.quoteCurrency())
                    .displayName(validation.symbol())
                    .isActive(true)
                    .collectEnabled(true)
                    .pricePrecision(4)
                    .createdAt(DateTimeUtil.nowUtc())
                    .updatedAt(DateTimeUtil.nowUtc())
                    .build();
            symbolConfigMapper.insert(config);
        } else if (!Boolean.TRUE.equals(existing.getIsActive()) || !Boolean.TRUE.equals(existing.getCollectEnabled())) {
            existing.setIsActive(true);
            existing.setCollectEnabled(true);
            existing.setUpdatedAt(DateTimeUtil.nowUtc());
            symbolConfigMapper.updateById(existing);
        }
        return validation.symbol();
    }

    /**
     * 批量导入候选交易对到 symbol_config
     */
    @Transactional
    public Map<String, Object> batchImportCollectableSymbols(
            List<String> symbols,
            String preferredQuoteCurrency,
            Boolean isActive,
            Boolean collectEnabled) {
        List<String> normalizedSymbols = normalizeSymbolList(symbols, preferredQuoteCurrency);
        if (normalizedSymbols.isEmpty()) {
            throw BusinessException.badRequest("请至少选择一个有效交易对");
        }

        List<String> imported = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        Map<String, String> invalid = new LinkedHashMap<>();

        for (String symbol : normalizedSymbols) {
            SymbolValidationResult validation = validateCandidateSymbol(symbol, preferredQuoteCurrency);
            if (!validation.valid()) {
                invalid.put(symbol, validation.message());
                continue;
            }

            SymbolConfig existing = getBySymbol(validation.symbol());
            if (existing != null) {
                skipped.add(validation.symbol());
                if (isActive != null || collectEnabled != null) {
                    boolean update = false;
                    if (isActive != null && !isActive.equals(existing.getIsActive())) {
                        existing.setIsActive(isActive);
                        update = true;
                    }
                    if (collectEnabled != null && !collectEnabled.equals(existing.getCollectEnabled())) {
                        existing.setCollectEnabled(collectEnabled);
                        update = true;
                    }
                    if (update) {
                        existing.setUpdatedAt(DateTimeUtil.nowUtc());
                        symbolConfigMapper.updateById(existing);
                    }
                }
                continue;
            }

            SymbolConfig config = SymbolConfig.builder()
                    .symbol(validation.symbol())
                    .baseCurrency(validation.baseCurrency())
                    .quoteCurrency(validation.quoteCurrency())
                    .displayName(validation.symbol())
                    .isActive(isActive == null ? true : isActive)
                    .collectEnabled(collectEnabled == null ? true : collectEnabled)
                    .pricePrecision(4)
                    .createdAt(DateTimeUtil.nowUtc())
                    .updatedAt(DateTimeUtil.nowUtc())
                    .build();
            symbolConfigMapper.insert(config);
            imported.add(validation.symbol());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("importedCount", imported.size());
        result.put("skippedCount", skipped.size());
        result.put("invalidCount", invalid.size());
        result.put("importedSymbols", imported);
        result.put("skippedSymbols", skipped);
        result.put("invalidSymbols", invalid);
        return result;
    }

    /**
     * 管理员设置候选池可用状态（按 std_symbol 生效）
     */
    @Transactional
    public int updateCandidateStatus(String rawSymbol, boolean enabled) {
        String normalizedSymbol = normalizeSymbol(rawSymbol, null);
        if (normalizedSymbol == null) {
            throw BusinessException.badRequest("交易对格式无效");
        }

        LambdaUpdateWrapper<InstrumentDim> wrapper = new LambdaUpdateWrapper<>();
        wrapper.eq(InstrumentDim::getStdSymbol, normalizedSymbol)
                .set(InstrumentDim::getStatus, enabled ? 1 : 0)
                .set(InstrumentDim::getUpdatedAt, DateTimeUtil.nowUtc());
        int updatedRows = instrumentDimMapper.update(null, wrapper);
        if (updatedRows == 0) {
            throw BusinessException.badRequest("映射中心不存在该交易对: " + normalizedSymbol);
        }

        LambdaUpdateWrapper<SymbolConfig> symbolWrapper = new LambdaUpdateWrapper<>();
        symbolWrapper.eq(SymbolConfig::getSymbol, normalizedSymbol)
                .set(SymbolConfig::getIsActive, enabled)
                .set(SymbolConfig::getCollectEnabled, enabled)
                .set(SymbolConfig::getUpdatedAt, DateTimeUtil.nowUtc());
        symbolConfigMapper.update(null, symbolWrapper);
        return updatedRows;
    }

    private void sanitizeAndFillSymbolConfig(SymbolConfig config) {
        String normalizedQuote = normalizeCurrency(config.getQuoteCurrency());
        String normalizedSymbol = normalizeSymbol(config.getSymbol(), normalizedQuote);
        if (normalizedSymbol != null) {
            config.setSymbol(normalizedSymbol);
        }
        if (config.getBaseCurrency() != null) {
            config.setBaseCurrency(normalizeCurrency(config.getBaseCurrency()));
        }
        if (config.getQuoteCurrency() != null) {
            config.setQuoteCurrency(normalizeCurrency(config.getQuoteCurrency()));
        } else {
            String quote = extractQuoteCurrency(config.getSymbol());
            if (quote != null) {
                config.setQuoteCurrency(quote);
            }
        }
        if (config.getBaseCurrency() == null && config.getSymbol() != null && config.getSymbol().contains("-")) {
            config.setBaseCurrency(config.getSymbol().split("-", 2)[0]);
        }
        if (config.getDisplayName() == null || config.getDisplayName().isBlank()) {
            config.setDisplayName(config.getSymbol());
        }
    }

    private void applyWriteRequest(SymbolConfig target, SymbolConfigWriteRequest request) {
        if (request.getSymbol() != null) {
            target.setSymbol(request.getSymbol());
        }
        if (request.getBaseCurrency() != null) {
            target.setBaseCurrency(request.getBaseCurrency());
        }
        if (request.getQuoteCurrency() != null) {
            target.setQuoteCurrency(request.getQuoteCurrency());
        }
        if (request.getDisplayName() != null) {
            target.setDisplayName(request.getDisplayName());
        }
        if (request.getIsActive() != null) {
            target.setIsActive(request.getIsActive());
        }
        if (request.getCollectEnabled() != null) {
            target.setCollectEnabled(request.getCollectEnabled());
        }
        if (request.getMinPrice() != null) {
            target.setMinPrice(request.getMinPrice());
        }
        if (request.getMaxPrice() != null) {
            target.setMaxPrice(request.getMaxPrice());
        }
        if (request.getPricePrecision() != null) {
            target.setPricePrecision(request.getPricePrecision());
        }
    }

    private List<String> normalizeSymbolList(List<String> symbols, String preferredQuoteCurrency) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String raw : symbols) {
            String normalized = normalizeSymbol(raw, preferredQuoteCurrency);
            if (normalized != null) {
                unique.add(normalized);
            }
        }
        return new ArrayList<>(unique);
    }

    private String normalizeSymbol(String rawSymbol, String preferredQuoteCurrency) {
        if (rawSymbol == null || rawSymbol.isBlank()) {
            return null;
        }
        String normalizedQuote = normalizeCurrency(preferredQuoteCurrency);
        String value = rawSymbol.trim()
                .toUpperCase(Locale.ROOT)
                .replace('_', '-')
                .replace('/', '-')
                .replace(" ", "");
        if (value.length() > 32) {
            return null;
        }

        if (value.contains("-")) {
            String[] parts = value.split("-");
            if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                return null;
            }
            String normalized = parts[0] + "-" + parts[1];
            return SYMBOL_PATTERN.matcher(normalized).matches() ? normalized : null;
        }

        if (normalizedQuote != null && value.endsWith(normalizedQuote) && value.length() > normalizedQuote.length()) {
            String base = value.substring(0, value.length() - normalizedQuote.length());
            String normalized = base + "-" + normalizedQuote;
            return SYMBOL_PATTERN.matcher(normalized).matches() ? normalized : null;
        }

        for (String quoteCurrency : loadKnownQuoteCurrencies()) {
            if (value.endsWith(quoteCurrency) && value.length() > quoteCurrency.length()) {
                String base = value.substring(0, value.length() - quoteCurrency.length());
                String normalized = base + "-" + quoteCurrency;
                return SYMBOL_PATTERN.matcher(normalized).matches() ? normalized : null;
            }
        }

        if (normalizedQuote != null) {
            String normalized = value + "-" + normalizedQuote;
            return SYMBOL_PATTERN.matcher(normalized).matches() ? normalized : null;
        }
        return null;
    }

    private List<String> loadKnownQuoteCurrencies() {
        return instrumentDimMapper.selectList(new QueryWrapper<InstrumentDim>().select("quote_currency")).stream()
                .map(InstrumentDim::getQuoteCurrency)
                .filter(item -> item != null && !item.isBlank())
                .map(this::normalizeCurrency)
                .filter(item -> item != null && !item.isBlank())
                .distinct()
                .sorted((a, b) -> Integer.compare(b.length(), a.length()))
                .toList();
    }

    private String normalizeCurrency(String rawCurrency) {
        if (rawCurrency == null || rawCurrency.isBlank()) {
            return null;
        }
        String normalized = rawCurrency.trim().toUpperCase(Locale.ROOT).replace("-", "").replace("_", "");
        if (normalized.isBlank() || normalized.length() > 12) {
            return null;
        }
        return normalized;
    }

    private String extractQuoteCurrency(String symbol) {
        if (symbol == null || !symbol.contains("-")) {
            return null;
        }
        String[] parts = symbol.split("-", 2);
        if (parts.length != 2) {
            return null;
        }
        return normalizeCurrency(parts[1]);
    }

    private static final class CandidateAggregate {
        private String symbol;
        private String baseCurrency;
        private String quoteCurrency;
        private Set<String> activeExchanges;
        private Set<String> allExchanges;

        private static CandidateAggregateBuilder builder() {
            return new CandidateAggregateBuilder();
        }

        private static final class CandidateAggregateBuilder {
            private final CandidateAggregate target = new CandidateAggregate();

            CandidateAggregateBuilder symbol(String symbol) {
                target.symbol = symbol;
                return this;
            }

            CandidateAggregateBuilder baseCurrency(String baseCurrency) {
                target.baseCurrency = baseCurrency;
                return this;
            }

            CandidateAggregateBuilder quoteCurrency(String quoteCurrency) {
                target.quoteCurrency = quoteCurrency;
                return this;
            }

            CandidateAggregateBuilder activeExchanges(Set<String> activeExchanges) {
                target.activeExchanges = activeExchanges;
                return this;
            }

            CandidateAggregateBuilder allExchanges(Set<String> allExchanges) {
                target.allExchanges = allExchanges;
                return this;
            }

            CandidateAggregate build() {
                return target;
            }
        }
    }

    private static final class QuoteAggregate {
        private final Set<String> stdSymbols = new LinkedHashSet<>();
        private final Set<String> exchanges = new LinkedHashSet<>();
    }

    public record SymbolValidationResult(
            boolean valid,
            String symbol,
            String baseCurrency,
            String quoteCurrency,
            List<String> exchanges,
            int exchangeCount,
            boolean alreadyConfigured,
            String message) {
        static SymbolValidationResult invalid(String symbol, String message) {
            return new SymbolValidationResult(false, symbol, null, null, List.of(), 0, false, message);
        }
    }
}
