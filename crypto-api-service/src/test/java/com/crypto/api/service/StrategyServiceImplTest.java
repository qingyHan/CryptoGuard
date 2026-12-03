package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.dto.StrategyDTO;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.repository.StrategyConfigMapper;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.security.AuthContext;
import com.crypto.api.service.impl.StrategyServiceImpl;
import com.crypto.common.exception.DataValidationException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StrategyServiceImplTest {

    @ParameterizedTest
    @ValueSource(strings = {"ethusdc", "eth_usdc", "eth/usdc", "ETH-USDC"})
    void symbolLookupUsesTheSameIdentityAsStrategyPersistence(String symbol) {
        authenticateStrategyUser("ROLE_USER");
        strategyService.getStrategiesBySymbol(symbol);
        ArgumentCaptor<QueryWrapper<StrategyConfig>> query = com.crypto.api.testsupport.MockitoGenericSupport.queryWrapperCaptor();
        verify(strategyConfigMapper).selectList(query.capture());
        query.getValue().getSqlSegment();

        Assertions.assertTrue(query.getValue().getParamNameValuePairs().containsValue("ETH-USDC"));
    }

    @Mock
    private StrategyConfigMapper strategyConfigMapper;

    @Mock
    private SymbolConfigService symbolConfigService;

    private StrategyServiceImpl strategyService;

    @BeforeEach
    void setUp() {
        strategyService = new StrategyServiceImpl(strategyConfigMapper, symbolConfigService);
    }

    @AfterEach
    void clearPrincipal() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateStrategyUser(String role) {
        var authentication = new UsernamePasswordAuthenticationToken("strategy-user", null, List.of());
        authentication.setDetails(AuthContext.builder().userId(7L).tenantId(1L).roles(List.of(role)).build());
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @Test
    void validateStrategyShouldRejectUnknownSymbol() {
        mockCollectableSymbols();
        StrategyDTO dto = baseStrategy("DOGE-USDT");
        List<StrategyParameterRules.Problem> problems = strategyService.checkStrategy(dto);
        Assertions.assertEquals(List.of("symbols"), problems.stream().map(StrategyParameterRules.Problem::field).toList());
        Assertions.assertEquals("NOT_COLLECTABLE", problems.get(0).code());
    }

    @Test
    void validateStrategyShouldAllowWildcardSymbol() {
        StrategyDTO dto = baseStrategy("*");
        Assertions.assertTrue(strategyService.checkStrategy(dto).isEmpty());
    }

    @Test
    void createStrategyIsRefusedWithTheProblemsNamed() {
        // FR-09：此前只说「Invalid strategy configuration」，看不出哪一项错
        StrategyDTO dto = baseStrategy("*");
        dto.setParameters(Map.of("threshold", 500, "timeWindow", 60));
        DataValidationException refused = Assertions.assertThrows(
                DataValidationException.class, () -> strategyService.createStrategy(dto));
        Assertions.assertTrue(refused.getMessage().contains("parameters.threshold"), refused.getMessage());
        verify(strategyConfigMapper, never()).insert(any(StrategyConfig.class));
    }

    @Test
    void enablingATypeTheEngineDoesNotRunIsAConflictButDisablingIsAllowed() {
        authenticateStrategyUser("ROLE_USER");
        // FR-39：已存在的旧类型策略不能启用（引擎不执行，启用后永不触发）；停用不受影响
        StrategyConfig legacy = new StrategyConfig();
        legacy.setId(9L);
        legacy.setStrategyType("VOLATILITY_ALERT");
        legacy.setTenantId(1L);
        when(strategyConfigMapper.selectOne(any())).thenReturn(legacy);

        BusinessException refused = Assertions.assertThrows(
                BusinessException.class, () -> strategyService.toggleStrategyEnabled(9L, true));
        Assertions.assertEquals(409, refused.getHttpStatus().value());
        Assertions.assertTrue(refused.getMessage().contains("VOLATILITY_ALERT"), refused.getMessage());

        when(strategyConfigMapper.update(any(StrategyConfig.class), any())).thenReturn(1);
        Assertions.assertTrue(strategyService.toggleStrategyEnabled(9L, false));
    }

    @Test
    void enablingAStrategyWhoseParametersBreakTheRulesIsAConflictNamingTheProblems() {
        authenticateStrategyUser("ROLE_USER");
        // 审查 R-06（用户决定）：FR-10 之后引擎跳过参数不合规的旧策略，启用接口却照常返回成功，用户看不出它没在运行
        StrategyConfig legacy = new StrategyConfig();
        legacy.setId(11L);
        legacy.setStrategyType("PRICE_SPIKE");
        legacy.setParameters(Map.of("threshold", 500, "timeWindow", 60));
        legacy.setTenantId(1L);
        when(strategyConfigMapper.selectOne(any())).thenReturn(legacy);

        BusinessException refused = Assertions.assertThrows(
                BusinessException.class, () -> strategyService.toggleStrategyEnabled(11L, true));
        Assertions.assertEquals(409, refused.getHttpStatus().value());
        Assertions.assertTrue(refused.getMessage().contains("参数不合规"), refused.getMessage());
        Assertions.assertTrue(refused.getMessage().contains("threshold"), refused.getMessage());
        verify(strategyConfigMapper, never()).update(any(StrategyConfig.class), any());

        when(strategyConfigMapper.update(any(StrategyConfig.class), any())).thenReturn(1);
        Assertions.assertTrue(strategyService.toggleStrategyEnabled(11L, false), "停用不受影响");

        legacy.setParameters(Map.of("threshold", 5, "timeWindow", 60));
        Assertions.assertTrue(strategyService.toggleStrategyEnabled(11L, true), "参数合规后可以启用");
    }

    @Test
    void administratorCannotReadOrChangeAnotherTenantsStrategy() {
        authenticateStrategyUser("ROLE_ADMIN");
        StrategyConfig foreign = StrategyConfig.builder().id(9L).tenantId(2L).build();
        when(strategyConfigMapper.selectById(9L)).thenReturn(foreign);

        Assertions.assertNull(strategyService.getStrategyById(9L));
        Assertions.assertFalse(strategyService.toggleStrategyEnabled(9L, false));
        ArgumentCaptor<QueryWrapper<StrategyConfig>> locked =
                com.crypto.api.testsupport.MockitoGenericSupport.queryWrapperCaptor();
        verify(strategyConfigMapper).selectOne(locked.capture());
        Assertions.assertTrue(locked.getValue().getSqlSegment().endsWith("FOR UPDATE"));
        Assertions.assertTrue(locked.getValue().getSqlSegment().contains("tenant_id"));
        Assertions.assertTrue(locked.getValue().getParamNameValuePairs().containsValue(1L));
        verify(strategyConfigMapper, never()).update(any(StrategyConfig.class), any());

        foreign.setTenantId(1L);
        foreign.setUserId(8L);
        Assertions.assertSame(foreign, strategyService.getStrategyById(9L));
    }

    @Test
    void unpagedListReturnsEveryStrategyUpToTheCap() {
        authenticateStrategyUser("ROLE_USER");
        // FR-47：此前不分页时调用 queryStrategies(1, 1000)，而分页把 size 截到 100，第 101 条起静默丢失
        List<StrategyConfig> all = java.util.stream.LongStream.rangeClosed(1, 150)
                .mapToObj(id -> StrategyConfig.builder().id(id).build()).toList();
        when(strategyConfigMapper.selectCount(any())).thenReturn(150L);
        when(strategyConfigMapper.selectList(any())).thenReturn(all);

        Assertions.assertEquals(150, strategyService.listAllStrategies().size());
    }

    @Test
    void unpagedListAboveTheCapIsRefusedWithAWayOut() {
        authenticateStrategyUser("ROLE_USER");
        when(strategyConfigMapper.selectCount(any())).thenReturn((long) StrategyServiceImpl.UNPAGED_LIMIT + 1);

        BusinessException refused = Assertions.assertThrows(BusinessException.class,
                () -> strategyService.listAllStrategies());
        Assertions.assertEquals(400, refused.getHttpStatus().value());
        Assertions.assertTrue(refused.getMessage().contains("current") && refused.getMessage().contains("size"),
                refused.getMessage());
        verify(strategyConfigMapper, never()).selectList(any());
    }

    @Test
    void createStrategyShouldNormalizeAndDeduplicateSymbols() {
        authenticateStrategyUser("ROLE_USER");
        when(symbolConfigService.getCollectableSymbols()).thenReturn(List.of(
                SymbolConfig.builder().symbol("BTC-USDT").build(),
                SymbolConfig.builder().symbol("ETH-USDT").build(),
                SymbolConfig.builder().symbol("ETH-USDC").build()));
        when(strategyConfigMapper.insert(any(StrategyConfig.class))).thenAnswer(invocation -> {
            StrategyConfig strategy = invocation.getArgument(0);
            strategy.setId(101L);
            return 1;
        });

        StrategyConfig created = strategyService.createStrategy(baseStrategy("btcusdt, ETH_USDT,btc-usdt, ethusdc, eth/usdc"));
        Assertions.assertEquals("BTC-USDT,ETH-USDT,ETH-USDC", created.getSymbols());

        ArgumentCaptor<StrategyConfig> captor = ArgumentCaptor.forClass(StrategyConfig.class);
        verify(strategyConfigMapper).insert(captor.capture());
        Assertions.assertEquals("BTC-USDT,ETH-USDT,ETH-USDC", captor.getValue().getSymbols());
    }

    private void mockCollectableSymbols() {
        when(symbolConfigService.getCollectableSymbols()).thenReturn(List.of(
                SymbolConfig.builder().symbol("BTC-USDT").build(),
                SymbolConfig.builder().symbol("ETH-USDT").build(),
                SymbolConfig.builder().symbol("SOL-USDT").build()));
    }

    private StrategyDTO baseStrategy(String symbols) {
        return StrategyDTO.builder()
                .strategyName("unit-test-strategy")
                .strategyType("PRICE_SPIKE")
                .symbols(symbols)
                .parameters(Map.of("threshold", 5, "timeWindow", 60))
                .enabled(true)
                .description("test")
                .build();
    }
}
