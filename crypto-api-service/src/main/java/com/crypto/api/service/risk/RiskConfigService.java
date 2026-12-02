package com.crypto.api.service.risk;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.crypto.api.entity.RiskExecutionConfig;
import com.crypto.api.repository.RiskExecutionConfigMapper;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Resolves tenant/user scoped realtime risk configuration and optional account snapshots.
 */
@Slf4j
@Service
public class RiskConfigService {

    private static final BigDecimal DEFAULT_ACCOUNT_EQUITY = new BigDecimal("10000");
    private static final BigDecimal DEFAULT_RISK_PCT = new BigDecimal("1.0");

    private final RiskExecutionConfigMapper configMapper;
    private final List<AccountPositionProvider> accountPositionProviders;

    public RiskConfigService(RiskExecutionConfigMapper configMapper,
            List<AccountPositionProvider> accountPositionProviders) {
        this.configMapper = configMapper;
        this.accountPositionProviders = accountPositionProviders == null ? List.of() : accountPositionProviders;
    }

    public ResolvedRiskContext resolve(
            Long tenantId,
            Long userId,
            String symbol,
            BigDecimal requestedAccountEquity,
            Double requestedRiskPct) {
        requireTenant(tenantId);
        RiskExecutionConfig config = selectConfig(tenantId, userId, normalizeSymbol(symbol));
        AccountPositionProvider.AccountSnapshot accountSnapshot = resolveAccountSnapshot(config, tenantId, userId, symbol);
        BigDecimal effectiveEquity = firstPositive(
                requestedAccountEquity,
                accountSnapshot == null ? null : accountSnapshot.accountEquity(),
                config == null ? null : config.getAccountEquity(),
                DEFAULT_ACCOUNT_EQUITY);
        BigDecimal effectiveRiskPct = sanitizeRiskPct(requestedRiskPct == null
                ? (config == null ? DEFAULT_RISK_PCT : config.getRiskPct())
                : BigDecimal.valueOf(requestedRiskPct));
        String configVersion = config == null || isBlank(config.getConfigVersion())
                ? "risk-default"
                : config.getConfigVersion();

        return new ResolvedRiskContext(
                effectiveEquity,
                effectiveRiskPct.doubleValue(),
                accountSnapshot == null ? AccountPositionProvider.AccountSnapshot.unavailable("CONFIG_FALLBACK", "no-provider") : accountSnapshot,
                config == null ? null : config,
                configVersion);
    }

    public List<RiskExecutionConfig> listConfigs(Long tenantId, Long userId) {
        requireTenant(tenantId);
        if (configMapper == null) {
            return List.of();
        }
        QueryWrapper<RiskExecutionConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("tenant_id", tenantId);
        if (userId != null) {
            wrapper.and(qw -> qw.isNull("user_id").or().eq("user_id", userId));
        } else {
            wrapper.isNull("user_id");
        }
        wrapper.orderByAsc("user_id", "symbol", "id");
        return configMapper.selectList(wrapper);
    }

    public RiskExecutionConfig saveConfig(Long tenantId, Long userId, Map<String, Object> request) {
        return saveConfig(tenantId, userId, request, false);
    }

    public RiskExecutionConfig saveConfig(
            Long tenantId,
            Long userId,
            Map<String, Object> request,
            boolean canManageTenantScope) {
        requireTenant(tenantId);
        requireUser(userId);
        if (configMapper == null) {
            throw new IllegalStateException("risk config mapper is unavailable");
        }
        Map<String, Object> safeRequest = request == null ? Map.of() : request;
        boolean tenantScope = parseBoolean(safeRequest.get("tenantScope"), false);
        if (tenantScope && !canManageTenantScope) {
            throw new AccessDeniedException("Tenant scoped risk config requires ADMIN or OPS role");
        }
        LocalDateTime now = DateTimeUtil.nowUtc();
        RiskExecutionConfig config = RiskExecutionConfig.builder()
                .id(parseLong(safeRequest.get("id")))
                .tenantId(tenantId)
                .userId(tenantScope ? null : userId)
                .symbol(normalizeSymbol(stringValue(safeRequest.get("symbol"), "*")))
                .riskPct(sanitizeRiskPct(parseBigDecimal(safeRequest.get("riskPct"), DEFAULT_RISK_PCT)))
                .accountEquity(firstPositive(parseBigDecimal(safeRequest.get("accountEquity"), DEFAULT_ACCOUNT_EQUITY), DEFAULT_ACCOUNT_EQUITY))
                .exposureWarnPct(parseBigDecimal(safeRequest.get("exposureWarnPct"), new BigDecimal("50.0")))
                .exposureLimitPct(parseBigDecimal(safeRequest.get("exposureLimitPct"), new BigDecimal("65.0")))
                .accountProvider(stringValue(safeRequest.get("accountProvider"), "CONFIG_FALLBACK"))
                .configVersion(stringValue(safeRequest.get("configVersion"), "risk-config-" + now))
                .enabled(parseBoolean(safeRequest.get("enabled"), true))
                .createdAt(now)
                .updatedAt(now)
                .build();
        if (config.getId() == null) {
            configMapper.insert(config);
        } else {
            UpdateWrapper<RiskExecutionConfig> wrapper = new UpdateWrapper<>();
            wrapper.eq("id", config.getId())
                    .eq("tenant_id", config.getTenantId());
            if (tenantScope) {
                wrapper.isNull("user_id");
            } else {
                wrapper.eq("user_id", config.getUserId());
            }
            int updated = configMapper.update(config, wrapper);
            if (updated <= 0) {
                throw new AccessDeniedException("Risk config is not accessible");
            }
        }
        return config;
    }

    public boolean deleteConfig(Long tenantId, Long userId, Long id) {
        return deleteConfig(tenantId, userId, id, false);
    }

    public boolean deleteConfig(Long tenantId, Long userId, Long id, boolean canManageTenantScope) {
        requireTenant(tenantId);
        requireUser(userId);
        if (configMapper == null || id == null || id <= 0) {
            return false;
        }
        QueryWrapper<RiskExecutionConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("id", id)
                .eq("tenant_id", tenantId);
        if (!canManageTenantScope) {
            wrapper.eq("user_id", userId);
        }
        return configMapper.delete(wrapper) > 0;
    }

    private static void requireTenant(Long tenantId) {
        if (tenantId == null || tenantId <= 0) {
            throw new AccessDeniedException("Risk config access requires a tenant");
        }
    }

    private static void requireUser(Long userId) {
        if (userId == null || userId <= 0) {
            throw new AccessDeniedException("Risk config changes require a user");
        }
    }

    private RiskExecutionConfig selectConfig(Long tenantId, Long userId, String symbol) {
        if (configMapper == null) {
            return null;
        }
        QueryWrapper<RiskExecutionConfig> wrapper = new QueryWrapper<>();
        wrapper.eq("tenant_id", tenantId)
                .eq("enabled", true)
                .and(qw -> {
                    if (userId != null) {
                        qw.eq("user_id", userId).or().isNull("user_id");
                    } else {
                        qw.isNull("user_id");
                    }
                })
                .in("symbol", List.of(symbol, "*"))
                .last("ORDER BY CASE WHEN user_id IS NULL THEN 1 ELSE 0 END, CASE WHEN symbol = '*' THEN 1 ELSE 0 END, id DESC LIMIT 1");
        try {
            return configMapper.selectOne(wrapper);
        } catch (Exception ex) {
            log.warn("Resolve risk config failed: tenantId={}, userId={}, symbol={}, reason={}",
                    tenantId, userId, symbol, ex.getMessage());
            return null;
        }
    }

    private AccountPositionProvider.AccountSnapshot resolveAccountSnapshot(
            RiskExecutionConfig config,
            Long tenantId,
            Long userId,
            String symbol) {
        String providerType = config == null || isBlank(config.getAccountProvider())
                ? "CONFIG_FALLBACK"
                : config.getAccountProvider();
        return accountPositionProviders.stream()
                .filter(provider -> providerType.equalsIgnoreCase(provider.providerType()))
                .findFirst()
                .map(provider -> safeSnapshot(provider, tenantId, userId, symbol))
                .orElseGet(() -> AccountPositionProvider.AccountSnapshot.unavailable(providerType, "provider-not-registered"));
    }

    private AccountPositionProvider.AccountSnapshot safeSnapshot(
            AccountPositionProvider provider,
            Long tenantId,
            Long userId,
            String symbol) {
        try {
            AccountPositionProvider.AccountSnapshot snapshot = provider.getSnapshot(tenantId, userId, symbol);
            return snapshot == null
                    ? AccountPositionProvider.AccountSnapshot.unavailable(provider.providerType(), "empty-snapshot")
                    : snapshot;
        } catch (Exception ex) {
            log.warn("Account position provider failed: provider={}, symbol={}, reason={}",
                    provider.providerType(), symbol, ex.getMessage());
            return AccountPositionProvider.AccountSnapshot.unavailable(provider.providerType(), "provider-error");
        }
    }

    private BigDecimal sanitizeRiskPct(BigDecimal value) {
        BigDecimal candidate = firstPositive(value, DEFAULT_RISK_PCT);
        return candidate.max(new BigDecimal("0.1")).min(new BigDecimal("5.0")).setScale(4, RoundingMode.HALF_UP);
    }

    private BigDecimal firstPositive(BigDecimal... values) {
        for (BigDecimal value : values) {
            if (value != null && value.compareTo(BigDecimal.ZERO) > 0) {
                return value;
            }
        }
        return DEFAULT_ACCOUNT_EQUITY;
    }

    private String normalizeSymbol(String symbol) {
        return symbol == null || symbol.isBlank() ? "*" : SymbolUtils.normalizeSymbol(symbol);
    }

    private Long parseLong(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private BigDecimal parseBigDecimal(Object value, BigDecimal fallback) {
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private boolean parseBoolean(Object value, boolean fallback) {
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        if (value instanceof Boolean boolValue) {
            return boolValue;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private String stringValue(Object value, String fallback) {
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value).trim();
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public record ResolvedRiskContext(
            BigDecimal accountEquity,
            Double riskPct,
            AccountPositionProvider.AccountSnapshot accountSnapshot,
            RiskExecutionConfig sourceConfig,
            String configVersion) {

        public BigDecimal currentExposure() {
            return accountSnapshot == null ? null : accountSnapshot.currentExposure();
        }

        public Map<String, Object> configPayload() {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("configVersion", configVersion);
            payload.put("effectiveAccountEquity", accountEquity);
            payload.put("effectiveRiskPct", riskPct);
            payload.put("source", sourceConfig == null ? "DEFAULTS" : "MYSQL");
            payload.put("tenantId", sourceConfig == null ? null : sourceConfig.getTenantId());
            payload.put("userId", sourceConfig == null ? null : sourceConfig.getUserId());
            payload.put("symbol", sourceConfig == null ? "*" : sourceConfig.getSymbol());
            payload.put("accountProvider", sourceConfig == null ? "CONFIG_FALLBACK" : sourceConfig.getAccountProvider());
            payload.put("resolvedAt", DateTimeUtil.nowUtc());
            return payload;
        }

        public Map<String, Object> accountPayload() {
            return accountSnapshot == null
                    ? AccountPositionProvider.AccountSnapshot.unavailable("CONFIG_FALLBACK", "no-provider").toMap()
                    : accountSnapshot.toMap();
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof ResolvedRiskContext other
                    && Objects.equals(accountEquity, other.accountEquity)
                    && Objects.equals(riskPct, other.riskPct)
                    && Objects.equals(configVersion, other.configVersion);
        }

        @Override
        public int hashCode() {
            return Objects.hash(accountEquity, riskPct, configVersion);
        }
    }
}
