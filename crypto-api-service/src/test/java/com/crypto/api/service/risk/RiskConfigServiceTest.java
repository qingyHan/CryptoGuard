package com.crypto.api.service.risk;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.crypto.api.entity.RiskExecutionConfig;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.RiskExecutionConfigMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.crypto.api.testsupport.MockitoGenericSupport.anyQueryWrapper;
import static com.crypto.api.testsupport.MockitoGenericSupport.anyUpdateWrapper;
import static com.crypto.api.testsupport.MockitoGenericSupport.queryWrapperCaptor;
import static com.crypto.api.testsupport.MockitoGenericSupport.updateWrapperCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RiskConfigServiceTest {

    @ParameterizedTest
    @ValueSource(strings = {"linkusdt", "link_usdt", "link/usdt", "LINK-USDT"})
    void savedAliasesAreSelectedByCanonicalMarketQueries(String symbol) {
        var mapper = mock(RiskExecutionConfigMapper.class);
        var service = new RiskConfigService(mapper, List.of());
        RiskExecutionConfig saved = service.saveConfig(1L, 42L,
                Map.of("symbol", symbol, "riskPct", "0.25", "configVersion", "risk-symbol-test"));
        when(mapper.selectOne(anyQueryWrapper())).thenAnswer(call -> {
            QueryWrapper<?> query = call.getArgument(0);
            query.getSqlSegment();
            return query.getParamNameValuePairs().containsValue(saved.getSymbol()) ? saved : null;
        });

        assertEquals("LINK-USDT", saved.getSymbol());
        var resolved = service.resolve(1L, 42L, "LINK-USDT", null, null);
        assertEquals("risk-symbol-test", resolved.configVersion());
        assertEquals(0.25d, resolved.riskPct());
    }

    @Test
    void incompleteIdentityCannotReadDefaultTenantOrCreateTenantPolicy() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        RiskConfigService service = new RiskConfigService(mapper, List.of());

        assertThrows(AccessDeniedException.class, () -> service.listConfigs(null, 42L));
        assertThrows(AccessDeniedException.class, () -> service.saveConfig(1L, null, Map.of()));
        assertThrows(AccessDeniedException.class, () -> service.deleteConfig(1L, null, 7L, true));
        verifyNoInteractions(mapper);
    }

    @Test
    void resolveShouldPreferRequestRiskAndExternalAccountSnapshot() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        when(mapper.selectOne(anyQueryWrapper())).thenReturn(RiskExecutionConfig.builder()
                .tenantId(1L)
                .userId(42L)
                .symbol("BTC-USDT")
                .riskPct(new BigDecimal("1.5"))
                .accountEquity(new BigDecimal("8000"))
                .exposureWarnPct(new BigDecimal("10"))
                .exposureLimitPct(new BigDecimal("15"))
                .accountProvider("TEST_EXCHANGE")
                .configVersion("risk-v2")
                .enabled(true)
                .build());
        AccountPositionProvider provider = new AccountPositionProvider() {
            @Override
            public String providerType() {
                return "TEST_EXCHANGE";
            }

            @Override
            public AccountSnapshot getSnapshot(Long tenantId, Long userId, String symbol) {
                return new AccountSnapshot(
                        true,
                        providerType(),
                        new BigDecimal("25000"),
                        new BigDecimal("5000"),
                        Map.of("accountId", "paper-1"));
            }
        };

        RiskConfigService service = new RiskConfigService(mapper, List.of(provider));
        RiskConfigService.ResolvedRiskContext context =
                service.resolve(1L, 42L, "BTC-USDT", null, 2.0d);

        assertEquals(new BigDecimal("25000"), context.accountEquity());
        assertEquals(2.0d, context.riskPct());
        assertEquals(new BigDecimal("5000"), context.accountSnapshot().currentExposure());
        assertEquals(new BigDecimal("10"), context.policy().exposureWarnPct());
        assertEquals(new BigDecimal("15"), context.policy().exposureLimitPct());
        assertEquals("risk-v2", context.configVersion());
        assertTrue((Boolean) context.accountPayload().get("available"));

        var requested = service.resolve(1L, 42L, "BTC-USDT", new BigDecimal("12000"), 99.0d);
        assertEquals(new BigDecimal("12000"), requested.accountEquity());
        assertEquals(5.0d, requested.riskPct());
        assertEquals(new BigDecimal("25000"), requested.accountPayload().get("accountEquity"));
    }

    @Test
    void missingPolicyUsesDefaultsAfterSuccessfulLookupAndKeepsNoopAccountUnknown() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        RiskConfigService service = new RiskConfigService(mapper, List.of(new NoopAccountPositionProvider()));

        var resolved = service.resolve(1L, 42L, "BTC-USDT", null, null);

        verify(mapper).selectOne(anyQueryWrapper());
        assertEquals("risk-default", resolved.configVersion());
        assertEquals("DEFAULTS", resolved.configPayload().get("source"));
        assertEquals(new BigDecimal("50.0"), resolved.policy().exposureWarnPct());
        assertEquals(new BigDecimal("65.0"), resolved.policy().exposureLimitPct());
        assertEquals(false, resolved.accountPayload().get("available"));
        assertNull(resolved.accountPayload().get("currentExposure"));
    }

    @ParameterizedTest
    @MethodSource("lookupFailures")
    void failedPolicyLookupPropagatesOriginalFailureWithoutCallingProvider(RuntimeException failure) {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        when(mapper.selectOne(anyQueryWrapper())).thenThrow(failure);
        AccountPositionProvider provider = mock(AccountPositionProvider.class);
        RiskConfigService service = new RiskConfigService(mapper, List.of(provider));

        assertSame(failure, assertThrows(RuntimeException.class,
                () -> service.resolve(1L, 42L, "BTC-USDT", null, null)));
        verifyNoInteractions(provider);
    }

    static Stream<RuntimeException> lookupFailures() {
        return Stream.of(new DataAccessResourceFailureException("mysql unavailable"),
                new QueryTimeoutException("mysql timeout"));
    }

    @Test
    void corruptedStoredThresholdIsAnInternalFailureEvenWithExplicitSizingParameters() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        when(mapper.selectOne(anyQueryWrapper())).thenReturn(RiskExecutionConfig.builder()
                .tenantId(1L)
                .userId(42L)
                .symbol("BTC-USDT")
                .riskPct(new BigDecimal("1.5"))
                .accountEquity(new BigDecimal("8000"))
                .exposureWarnPct(new BigDecimal("20"))
                .exposureLimitPct(new BigDecimal("15"))
                .configVersion("damaged-v1")
                .enabled(true)
                .build());
        RiskConfigService service = new RiskConfigService(mapper, List.of());

        assertThrows(DataRetrievalFailureException.class,
                () -> service.resolve(1L, 42L, "BTC-USDT", new BigDecimal("12000"), 2.0d));
    }

    @Test
    void invalidSnapshotCannotSupplyAccountEvidenceOrSizingEquity() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        AccountPositionProvider provider = mock(AccountPositionProvider.class);
        when(provider.providerType()).thenReturn("CONFIG_FALLBACK");
        when(provider.getSnapshot(1L, 42L, "BTC-USDT"))
                .thenReturn(new AccountPositionProvider.AccountSnapshot(true, "CONFIG_FALLBACK",
                        new BigDecimal("25000"), null, Map.of()));
        RiskConfigService service = new RiskConfigService(mapper, List.of(provider));

        var resolved = service.resolve(1L, 42L, "BTC-USDT", null, null);

        assertEquals(new BigDecimal("10000"), resolved.accountEquity());
        assertEquals(false, resolved.accountPayload().get("available"));
        assertNull(resolved.accountPayload().get("accountEquity"));
        assertNull(resolved.accountPayload().get("currentExposure"));
        assertEquals(Map.of("reason", "invalid-snapshot"), resolved.accountPayload().get("metadata"));
    }

    @Test
    void nonFiniteRiskPercentageIsRejectedBeforePolicyLookup() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        RiskConfigService service = new RiskConfigService(mapper, List.of());

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.resolve(1L, 42L, "BTC-USDT", null, Double.NaN));

        assertEquals(HttpStatus.BAD_REQUEST, exception.getHttpStatus());
        verifyNoInteractions(mapper);
    }

    @ParameterizedTest
    @MethodSource("invalidThresholds")
    void saveConfigRejectsInvalidOrUnrepresentableThresholds(Map<String, Object> request) {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        RiskConfigService service = new RiskConfigService(mapper, List.of());

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.saveConfig(1L, 42L, request));

        assertEquals(HttpStatus.BAD_REQUEST, exception.getHttpStatus());
        verifyNoInteractions(mapper);
    }

    static Stream<Map<String, Object>> invalidThresholds() {
        return Stream.of(
                Map.of("exposureWarnPct", "NaN"),
                Map.of("exposureWarnPct", "-1"),
                Map.of("exposureWarnPct", "0", "exposureLimitPct", "0"),
                Map.of("exposureWarnPct", "20", "exposureLimitPct", "15"),
                Map.of("exposureWarnPct", "0", "exposureLimitPct", "0.00001"),
                Map.of("exposureLimitPct", "10000"));
    }

    @Test
    void saveConfigAllowsZeroWarningAndRepresentableExposureAboveOneHundredPercent() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        RiskConfigService service = new RiskConfigService(mapper, List.of());

        RiskExecutionConfig saved = service.saveConfig(1L, 42L,
                Map.of("exposureWarnPct", "0", "exposureLimitPct", "150.12500"));

        assertEquals(BigDecimal.ZERO, saved.getExposureWarnPct());
        assertEquals(new BigDecimal("150.12500"), saved.getExposureLimitPct());
        verify(mapper).insert(saved);
    }

    @Test
    void saveConfigShouldClampRiskPctAndUseUserScopeByDefault() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        when(mapper.insert(any(RiskExecutionConfig.class))).thenReturn(1);
        RiskConfigService service = new RiskConfigService(mapper, List.of(new NoopAccountPositionProvider()));

        RiskExecutionConfig saved = service.saveConfig(1L, 42L, Map.of(
                "symbol", "eth-usdt",
                "riskPct", "99",
                "accountEquity", "12000"));

        assertEquals(42L, saved.getUserId());
        assertEquals("ETH-USDT", saved.getSymbol());
        assertEquals(new BigDecimal("5.0000"), saved.getRiskPct());
        assertEquals(new BigDecimal("12000"), saved.getAccountEquity());
    }

    @Test
    void saveConfigShouldRejectTenantScopeForRegularUser() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        RiskConfigService service = new RiskConfigService(mapper, List.of(new NoopAccountPositionProvider()));

        assertThrows(AccessDeniedException.class, () -> service.saveConfig(1L, 42L, Map.of(
                "tenantScope", true,
                "symbol", "*"), false));
    }

    @Test
    void saveConfigShouldAllowTenantScopeForAdminOrOps() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        when(mapper.insert(any(RiskExecutionConfig.class))).thenReturn(1);
        RiskConfigService service = new RiskConfigService(mapper, List.of(new NoopAccountPositionProvider()));

        RiskExecutionConfig saved = service.saveConfig(1L, 42L, Map.of(
                "tenantScope", true,
                "symbol", "*"), true);

        assertEquals(null, saved.getUserId());
        assertEquals("*", saved.getSymbol());
    }

    @Test
    void saveConfigShouldScopeUpdateToCurrentUser() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        when(mapper.update(any(RiskExecutionConfig.class), anyUpdateWrapper())).thenReturn(1);
        RiskConfigService service = new RiskConfigService(mapper, List.of(new NoopAccountPositionProvider()));

        RiskExecutionConfig saved = service.saveConfig(1L, 42L, Map.of(
                "id", 7L,
                "symbol", "btc-usdt",
                "riskPct", "2.5"), false);

        assertEquals(7L, saved.getId());
        assertEquals(42L, saved.getUserId());
        ArgumentCaptor<UpdateWrapper<RiskExecutionConfig>> captor = updateWrapperCaptor();
        verify(mapper).update(any(RiskExecutionConfig.class), captor.capture());
        String sqlSegment = captor.getValue().getSqlSegment().toLowerCase();
        assertTrue(sqlSegment.contains("id"));
        assertTrue(sqlSegment.contains("tenant_id"));
        assertTrue(sqlSegment.contains("user_id"));
        assertTrue(!sqlSegment.contains("is null"));
        verify(mapper, never()).updateById(any(RiskExecutionConfig.class));
    }

    @Test
    void saveConfigShouldRejectUpdateOutsideCurrentScope() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        when(mapper.update(any(RiskExecutionConfig.class), anyUpdateWrapper())).thenReturn(0);
        RiskConfigService service = new RiskConfigService(mapper, List.of(new NoopAccountPositionProvider()));

        assertThrows(AccessDeniedException.class, () -> service.saveConfig(1L, 42L, Map.of(
                "id", 7L,
                "symbol", "btc-usdt"), false));
        verify(mapper, never()).updateById(any(RiskExecutionConfig.class));
    }

    @Test
    void saveConfigShouldScopeTenantUpdateToTenantRowsOnly() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        when(mapper.update(any(RiskExecutionConfig.class), anyUpdateWrapper())).thenReturn(1);
        RiskConfigService service = new RiskConfigService(mapper, List.of(new NoopAccountPositionProvider()));

        service.saveConfig(1L, 42L, Map.of(
                "id", 9L,
                "tenantScope", true,
                "symbol", "*"), true);

        ArgumentCaptor<UpdateWrapper<RiskExecutionConfig>> captor = updateWrapperCaptor();
        verify(mapper).update(any(RiskExecutionConfig.class), captor.capture());
        String sqlSegment = captor.getValue().getSqlSegment().toLowerCase();
        assertTrue(sqlSegment.contains("tenant_id"));
        assertTrue(sqlSegment.contains("user_id is null"));
    }

    @Test
    void deleteConfigShouldNotDeleteTenantScopeForRegularUser() {
        RiskExecutionConfigMapper mapper = mock(RiskExecutionConfigMapper.class);
        when(mapper.delete(anyQueryWrapper())).thenReturn(1);
        RiskConfigService service = new RiskConfigService(mapper, List.of(new NoopAccountPositionProvider()));

        assertTrue(service.deleteConfig(1L, 42L, 7L, false));

        ArgumentCaptor<QueryWrapper<RiskExecutionConfig>> captor = queryWrapperCaptor();
        verify(mapper).delete(captor.capture());
        String sqlSegment = captor.getValue().getSqlSegment().toLowerCase();
        assertTrue(sqlSegment.contains("user_id"));
        assertTrue(!sqlSegment.contains("is null"));
    }
}
