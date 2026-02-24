package com.crypto.api.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.crypto.api.dto.PageResult;
import com.crypto.api.dto.StrategyDTO;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.repository.StrategyConfigMapper;
import com.crypto.api.service.SymbolConfigService;
import com.crypto.api.service.StrategyService;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.common.exception.DataValidationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 策略服务实现
 * <p>
 * 管理用户的预警策略配置。包含参数校验、类型转换及 CRUD 操作。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class StrategyServiceImpl implements StrategyService {

    private final StrategyConfigMapper strategyConfigMapper;
    private final SymbolConfigService symbolConfigService;

    public StrategyServiceImpl(StrategyConfigMapper strategyConfigMapper,
            SymbolConfigService symbolConfigService) {
        this.strategyConfigMapper = strategyConfigMapper;
        this.symbolConfigService = symbolConfigService;
    }

    @Override
    public PageResult<StrategyConfig> queryStrategies(Long current, Long size) {
        if (current == null || current < 1) {
            current = 1L;
        }
        if (size == null || size < 1) {
            size = 20L;
        }
        if (size > 100) {
            size = 100L;
        }

        Page<StrategyConfig> page = new Page<>(current, size);
        LambdaQueryWrapper<StrategyConfig> queryWrapper = new LambdaQueryWrapper<>();
        applyTenantFilter(queryWrapper);
        queryWrapper.orderByDesc(StrategyConfig::getCreatedAt);

        Page<StrategyConfig> resultPage = strategyConfigMapper.selectPage(page, queryWrapper);
        log.debug("Queried {} strategies, total: {}", resultPage.getRecords().size(), resultPage.getTotal());

        return PageResult.of(resultPage);
    }

    @Override
    public List<StrategyConfig> getStrategiesByType(String strategyType) {
        QueryWrapper<StrategyConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("enabled", 1).eq("strategy_type", strategyType);
        applyTenantFilter(wrapper);
        return strategyConfigMapper.selectList(wrapper);
    }

    @Override
    public List<StrategyConfig> getAllEnabledStrategies() {
        QueryWrapper<StrategyConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("enabled", 1);
        applyTenantFilter(wrapper);
        return strategyConfigMapper.selectList(wrapper);
    }

    @Override
    public StrategyConfig getStrategyById(Long id) {
        StrategyConfig strategy = strategyConfigMapper.selectById(id);
        if (strategy != null && !isAuthorized(strategy)) {
            return null;
        }
        if (strategy == null) {
            log.warn("Strategy not found: id={}", id);
        }
        return strategy;
    }

    @Override
    @Transactional
    public StrategyConfig createStrategy(StrategyDTO strategyDTO) {
        // 验证策略配置
        if (!validateStrategy(strategyDTO)) {
            throw new DataValidationException("Invalid strategy configuration");
        }
        String normalizedSymbols = normalizeAndValidateSymbols(strategyDTO.getSymbols());
        if (normalizedSymbols == null) {
            throw new DataValidationException("Invalid symbols: " + strategyDTO.getSymbols());
        }

        // 兼容处理：前端传参可能是 Boolean, Integer(0/1) 或 String
        Object enabledObj = strategyDTO.getEnabled();
        Boolean enabled = false;
        if (enabledObj == null) {
            enabled = false;
        } else if (enabledObj instanceof Boolean) {
            enabled = (Boolean) enabledObj;
        } else if (enabledObj instanceof Integer) {
            enabled = ((Integer) enabledObj) == 1;
        } else if (enabledObj instanceof Number) {
            enabled = ((Number) enabledObj).intValue() == 1;
        } else {
            enabled = Boolean.parseBoolean(enabledObj.toString());
        }
        
        // 转换为实体
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        Long userId = CurrentUserContext.userIdOrNull();
        StrategyConfig strategy = StrategyConfig.builder()
                .strategyName(strategyDTO.getStrategyName())
                .strategyType(strategyDTO.getStrategyType())
                .symbols(normalizedSymbols)
                .enabled(enabled)
                .parameters(strategyDTO.getParameters())
                .description(strategyDTO.getDescription())
                .tenantId(tenantId)
                .userId(userId)
                .visibility("PRIVATE")
                .version(1)
                .isDeleted(0)
                .triggerCount(0L)
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build();

        int inserted = strategyConfigMapper.insert(strategy);
        if (inserted > 0) {
            log.info("Created strategy: id={}, name={}, type={}",
                    strategy.getId(), strategy.getStrategyName(), strategy.getStrategyType());
            return strategy;
        }

        throw new RuntimeException("Failed to create strategy");
    }

    @Override
    @Transactional
    public StrategyConfig updateStrategy(Long id, StrategyDTO strategyDTO) {
        // 检查策略是否存在
        StrategyConfig existing = strategyConfigMapper.selectById(id);
        if (existing == null) {
            throw new DataValidationException("Strategy not found: id=" + id);
        }
        if (!isAuthorized(existing)) {
            throw new DataValidationException("Strategy not accessible: id=" + id);
        }

        // 验证策略配置
        if (!validateStrategy(strategyDTO)) {
            throw new DataValidationException("Invalid strategy configuration");
        }
        String normalizedSymbols = normalizeAndValidateSymbols(strategyDTO.getSymbols());
        if (normalizedSymbols == null) {
            throw new DataValidationException("Invalid symbols: " + strategyDTO.getSymbols());
        }

        // 更新字段
        existing.setStrategyName(strategyDTO.getStrategyName());
        existing.setStrategyType(strategyDTO.getStrategyType());
        existing.setSymbols(normalizedSymbols);
        existing.setParameters(strategyDTO.getParameters());
        existing.setDescription(strategyDTO.getDescription());
        existing.setUpdatedAt(LocalDateTime.now());

        // 转换enabled字段：前端可能传1/0，后端需要Boolean
        if (strategyDTO.getEnabled() != null) {
            Object enabledObj = strategyDTO.getEnabled();
            Boolean enabled = false;
            if (enabledObj instanceof Boolean) {
                enabled = (Boolean) enabledObj;
            } else if (enabledObj instanceof Integer) {
                enabled = ((Integer) enabledObj) == 1;
            } else if (enabledObj instanceof Number) {
                enabled = ((Number) enabledObj).intValue() == 1;
            } else {
                enabled = Boolean.parseBoolean(enabledObj.toString());
            }
            existing.setEnabled(enabled);
        }

        int updated = strategyConfigMapper.updateById(existing);
        if (updated > 0) {
            log.info("Updated strategy: id={}, name={}", id, existing.getStrategyName());
            return existing;
        }

        throw new RuntimeException("Failed to update strategy");
    }

    @Override
    @Transactional
    public boolean deleteStrategy(Long id) {
        StrategyConfig existing = strategyConfigMapper.selectById(id);
        if (existing == null) {
            return false;
        }
        if (!isAuthorized(existing)) {
            return false;
        }
        int deleted = strategyConfigMapper.deleteById(id);
        log.info("Deleted strategy: id={}, success={}", id, deleted > 0);
        return deleted > 0;
    }

    @Override
    @Transactional
    public boolean toggleStrategyEnabled(Long id, Boolean enabled) {
        StrategyConfig existing = strategyConfigMapper.selectById(id);
        if (existing == null) {
            return false;
        }
        if (!isAuthorized(existing)) {
            return false;
        }
        StrategyConfig config = new StrategyConfig();
        config.setId(id);
        config.setEnabled(enabled);
        config.setUpdatedAt(LocalDateTime.now());
        int updated = strategyConfigMapper.updateById(config);
        log.info("Toggled strategy {} enabled status to {}: success={}",
                id, enabled, updated > 0);
        return updated > 0;
    }

    @Override
    @Transactional
    public boolean updateTriggerInfo(Long id) {
        StrategyConfig existing = strategyConfigMapper.selectById(id);
        if (existing == null) {
            return false;
        }
        StrategyConfig config = new StrategyConfig();
        config.setId(id);
        config.setTriggerCount(existing.getTriggerCount() == null ? 1L : existing.getTriggerCount() + 1);
        config.setLastTriggerTime(LocalDateTime.now());
        config.setUpdatedAt(LocalDateTime.now());
        int updated = strategyConfigMapper.updateById(config);
        log.debug("Updated trigger info for strategy {}: success={}", id, updated > 0);
        return updated > 0;
    }

    @Override
    public List<StrategyConfig> getStrategiesBySymbol(String symbol) {
        String normalizedSymbol = normalizeSymbolToken(symbol);
        if (normalizedSymbol == null) {
            return List.of();
        }
        QueryWrapper<StrategyConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("enabled", 1)
                .and(qw -> qw.eq("symbols", "*")
                        .or()
                        .apply("FIND_IN_SET({0}, REPLACE(symbols, ' ', '')) > 0", normalizedSymbol));
        applyTenantFilter(wrapper);
        return strategyConfigMapper.selectList(wrapper);
    }

    @Override
    public List<Map<String, Object>> countByType() {
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        return strategyConfigMapper.countByType(tenantId);
    }

    @Override
    public Long countEnabled() {
        QueryWrapper<StrategyConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("enabled", 1);
        applyTenantFilter(wrapper);
        return strategyConfigMapper.selectCount(wrapper);
    }

    @Override
    public boolean validateStrategy(StrategyDTO strategyDTO) {
        if (strategyDTO == null) {
            log.warn("Strategy DTO is null");
            return false;
        }

        if (strategyDTO.getStrategyName() == null || strategyDTO.getStrategyName().trim().isEmpty()) {
            log.warn("Strategy name is required");
            return false;
        }

        if (strategyDTO.getStrategyType() == null || strategyDTO.getStrategyType().trim().isEmpty()) {
            log.warn("Strategy type is required");
            return false;
        }

        // 验证策略类型 - 支持前端使用的类型
        String type = strategyDTO.getStrategyType();
        // 支持的类型：前端类型和后端类型
        boolean isValidType = type.equals("PRICE_SPIKE") || type.equals("PRICE_DROP") 
                || type.equals("PRICE_ALERT") || type.equals("VOLUME_ANOMALY")
                || type.equals("VOLUME_ALERT") || type.equals("WHALE_TRADE")
                || type.equals("WHALE_ALERT") || type.equals("VOLATILITY_ALERT");
        
        if (!isValidType) {
            log.warn("Invalid strategy type: {}", type);
            return false;
        }

        if (strategyDTO.getSymbols() == null || strategyDTO.getSymbols().trim().isEmpty()) {
            log.warn("Symbols are required");
            return false;
        }
        if (normalizeAndValidateSymbols(strategyDTO.getSymbols()) == null) {
            log.warn("Invalid symbols, not in collectable pool: {}", strategyDTO.getSymbols());
            return false;
        }

        if (strategyDTO.getParameters() == null || strategyDTO.getParameters().isEmpty()) {
            log.warn("Parameters are required");
            return false;
        }

        return true;
    }

    private void applyTenantFilter(QueryWrapper<StrategyConfig> wrapper) {
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null) {
            wrapper.eq("tenant_id", tenantId);
        }
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull("user_id").or().eq("user_id", userId));
        }
    }

    private void applyTenantFilter(LambdaQueryWrapper<StrategyConfig> wrapper) {
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null) {
            wrapper.eq(StrategyConfig::getTenantId, tenantId);
        }
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull(StrategyConfig::getUserId).or().eq(StrategyConfig::getUserId, userId));
        }
    }

    private boolean isAuthorized(StrategyConfig strategy) {
        if (strategy == null) {
            return false;
        }
        if (CurrentUserContext.isAdmin()) {
            return true;
        }
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null && strategy.getTenantId() != null && !tenantId.equals(strategy.getTenantId())) {
            return false;
        }
        Long userId = CurrentUserContext.userIdOrNull();
        if (strategy.getUserId() == null) {
            return true;
        }
        return userId != null && userId.equals(strategy.getUserId());
    }

    private String normalizeAndValidateSymbols(String rawSymbols) {
        if (rawSymbols == null || rawSymbols.isBlank()) {
            return null;
        }

        String trimmed = rawSymbols.trim();
        if ("*".equals(trimmed)) {
            return "*";
        }

        Set<String> collectableSet = loadCollectableSymbolSet();
        if (collectableSet.isEmpty()) {
            log.warn("Collectable symbol pool is empty, reject strategy symbols: {}", rawSymbols);
            return null;
        }

        String[] tokens = trimmed.split(",");
        List<String> normalized = new ArrayList<>();
        Set<String> unique = new LinkedHashSet<>();
        for (String token : tokens) {
            String symbol = normalizeSymbolToken(token);
            if (symbol == null || "*".equals(symbol)) {
                return null;
            }
            if (!collectableSet.contains(symbol)) {
                return null;
            }
            if (unique.add(symbol)) {
                normalized.add(symbol);
            }
        }

        if (normalized.isEmpty()) {
            return null;
        }
        return String.join(",", normalized);
    }

    private Set<String> loadCollectableSymbolSet() {
        return symbolConfigService.getCollectableSymbols().stream()
                .map(config -> normalizeSymbolToken(config.getSymbol()))
                .filter(symbol -> symbol != null && !"*".equals(symbol))
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    private String normalizeSymbolToken(String rawSymbol) {
        if (rawSymbol == null || rawSymbol.isBlank()) {
            return null;
        }
        String normalized = rawSymbol.trim().toUpperCase().replace('_', '-');
        if (!normalized.contains("-") && normalized.endsWith("USDT") && normalized.length() > 4) {
            normalized = normalized.substring(0, normalized.length() - 4) + "-USDT";
        }
        if (normalized.length() > 32) {
            return null;
        }
        return normalized;
    }
}
