package com.crypto.api.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.crypto.api.dto.PageResult;
import com.crypto.api.dto.StrategyDTO;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.StrategyConfigMapper;
import com.crypto.api.service.StrategyParameterRules;
import com.crypto.api.service.SymbolConfigService;
import com.crypto.api.service.StrategyService;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.common.exception.DataValidationException;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    /** 不分页列表的硬上限：超过时拒绝，而不是只给一部分（FR-47）。 */
    public static final int UNPAGED_LIMIT = 1000;

    @Override
    public List<StrategyConfig> listAllStrategies() {
        LambdaQueryWrapper<StrategyConfig> counted = new LambdaQueryWrapper<>();
        applyTenantFilter(counted);
        long total = strategyConfigMapper.selectCount(counted);
        if (total > UNPAGED_LIMIT) {
            throw BusinessException.badRequest("策略共 " + total + " 条，超过不分页上限 " + UNPAGED_LIMIT
                    + " 条，请带 current 与 size 分页读取");
        }
        LambdaQueryWrapper<StrategyConfig> listed = new LambdaQueryWrapper<>();
        applyTenantFilter(listed);
        listed.orderByDesc(StrategyConfig::getCreatedAt);
        return strategyConfigMapper.selectList(listed);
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
    public List<StrategyConfig> listEnabledStrategiesForMonitoring() {
        QueryWrapper<StrategyConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("enabled", 1).eq("is_deleted", 0);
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
        String normalizedSymbols = requireValid(strategyDTO);

        // enabled 字段：DTO 已声明为 Boolean，直接使用
        Boolean enabled = strategyDTO.getEnabled() != null ? strategyDTO.getEnabled() : false;
        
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
                .createdAt(DateTimeUtil.nowUtc())
                .updatedAt(DateTimeUtil.nowUtc())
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

        String normalizedSymbols = requireValid(strategyDTO);

        // 更新字段
        existing.setStrategyName(strategyDTO.getStrategyName());
        existing.setStrategyType(strategyDTO.getStrategyType());
        existing.setSymbols(normalizedSymbols);
        existing.setParameters(strategyDTO.getParameters());
        existing.setDescription(strategyDTO.getDescription());
        existing.setUpdatedAt(DateTimeUtil.nowUtc());

        // enabled 字段：DTO 已声明为 Boolean，直接使用
        if (strategyDTO.getEnabled() != null) {
            existing.setEnabled(strategyDTO.getEnabled());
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
        if (Boolean.TRUE.equals(enabled) && !StrategyParameterRules.executes(existing.getStrategyType())) {
            // FR-39：引擎不执行的旧类型，启用后永不触发
            throw BusinessException.conflict("策略类型 " + existing.getStrategyType() + " 引擎不执行，不能启用");
        }
        if (Boolean.TRUE.equals(enabled)) {
            // 审查 R-06：参数不合规的旧策略引擎会跳过（FR-10），启用后永不触发；拒绝并点名问题
            List<StrategyParameterRules.Problem> problems =
                    StrategyParameterRules.check(existing.getStrategyType(), existing.getParameters());
            if (!problems.isEmpty()) {
                throw BusinessException.conflict("参数不合规，不能启用：" + problems.stream()
                        .map(StrategyParameterRules.Problem::message)
                        .collect(java.util.stream.Collectors.joining("；")));
            }
        }
        StrategyConfig config = new StrategyConfig();
        config.setId(id);
        config.setEnabled(enabled);
        config.setUpdatedAt(DateTimeUtil.nowUtc());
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
        config.setLastTriggerTime(DateTimeUtil.nowUtc());
        config.setUpdatedAt(DateTimeUtil.nowUtc());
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
        return strategyConfigMapper.countByType(
                tenantId,
                CurrentUserContext.userIdOrNull(),
                CurrentUserContext.isAdmin());
    }

    @Override
    public Long countEnabled() {
        QueryWrapper<StrategyConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("enabled", 1);
        applyTenantFilter(wrapper);
        return strategyConfigMapper.selectCount(wrapper);
    }

    @Override
    public List<StrategyParameterRules.Problem> checkStrategy(StrategyDTO strategyDTO) {
        List<StrategyParameterRules.Problem> problems = new ArrayList<>();
        if (strategyDTO.getStrategyName() == null || strategyDTO.getStrategyName().isBlank()) {
            problems.add(new StrategyParameterRules.Problem("strategyName", "REQUIRED", "策略名称必填"));
        }
        if (strategyDTO.getStrategyType() == null || strategyDTO.getStrategyType().isBlank()) {
            problems.add(new StrategyParameterRules.Problem("strategyType", "REQUIRED", "策略类型必填"));
        } else {
            problems.addAll(StrategyParameterRules.check(strategyDTO.getStrategyType(), strategyDTO.getParameters()));
        }
        if (strategyDTO.getSymbols() == null || strategyDTO.getSymbols().isBlank()) {
            problems.add(new StrategyParameterRules.Problem("symbols", "REQUIRED", "交易对必填"));
        } else if (normalizeAndValidateSymbols(strategyDTO.getSymbols()) == null) {
            problems.add(new StrategyParameterRules.Problem("symbols", "NOT_COLLECTABLE",
                    "交易对不在可采集范围内：" + strategyDTO.getSymbols()));
        }
        return problems;
    }

    /** 不合格时以全部问题拒绝（FR-09：此前只说「Invalid strategy configuration」）；合格时返回规范化的交易对。 */
    private String requireValid(StrategyDTO strategyDTO) {
        List<StrategyParameterRules.Problem> problems = checkStrategy(strategyDTO);
        if (!problems.isEmpty()) {
            throw new DataValidationException("Invalid strategy configuration: " + problems.stream()
                    .map(problem -> problem.field() + " " + problem.message())
                    .collect(java.util.stream.Collectors.joining("；")));
        }
        return normalizeAndValidateSymbols(strategyDTO.getSymbols());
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
        if (tenantId == null || strategy.getTenantId() == null || !tenantId.equals(strategy.getTenantId())) {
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
