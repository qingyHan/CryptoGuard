package com.crypto.api.service.risk;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.crypto.api.entity.RiskExecutionConfig;
import com.crypto.api.repository.RiskExecutionConfigMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        assertEquals(new BigDecimal("5000"), context.currentExposure());
        assertEquals("risk-v2", context.configVersion());
        assertTrue((Boolean) context.accountPayload().get("available"));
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
