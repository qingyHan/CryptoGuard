package com.crypto.api.service;

import com.crypto.api.config.MybatisPlusConfig;
import com.crypto.api.config.MysqlDataSourceConfig;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.CognitionKpiQueryRequest;
import com.crypto.api.dto.StrategyDTO;
import com.crypto.api.entity.PaperTradingPosition;
import com.crypto.api.entity.RiskExecutionConfig;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.entity.User;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.PaperTradingPositionMapper;
import com.crypto.api.repository.PaperTradingTradeMapper;
import com.crypto.api.repository.RiskExecutionConfigMapper;
import com.crypto.api.repository.StrategyConfigMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.security.AuthContext;
import com.crypto.api.service.impl.StrategyServiceImpl;
import com.crypto.api.service.kpi.AgentExperienceKpiQuery;
import com.crypto.api.service.kpi.DecisionQualityKpiQuery;
import com.crypto.api.service.kpi.FeedbackKpiQuery;
import com.crypto.api.service.kpi.PaperTradingKpiQuery;
import com.crypto.api.service.risk.RiskConfigService;
import com.crypto.api.service.risk.AccountPositionProvider;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.crypto.api.service.support.PaperTradingAccountSummary;
import com.crypto.api.service.support.PaperTradingFeedService;
import com.crypto.api.service.support.PaperTradingPersistenceService;
import com.crypto.api.service.support.RealtimeRiskDecisionEngine;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.crypto.api.testsupport.MockitoGenericSupport.anyResultSetExtractor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Caller-provisioned isolated MySQL only; production migrations, factory, mappers and identity services. */
@Tag("integration")
@EnabledIfSystemProperty(named = "test.market.mysql.url", matches = ".+")
class MarketIdentityMysqlIntegrationTest {
    private static SqlSessionTemplate session;
    private User user;

    @BeforeAll
    static void initializeSchemaAndProductionFactory() throws Exception {
        String url = Objects.requireNonNull(System.getProperty("test.market.mysql.url"), "An isolated MySQL URL is required");
        var dataSource = new DriverManagerDataSource(url,
                System.getProperty("test.market.mysql.user"), System.getProperty("test.market.mysql.password"));
        Flyway.configure().dataSource(dataSource).locations("filesystem:"
                + Path.of("..", "docker", "mysql", "migrations").toAbsolutePath()).load().migrate();
        var factory = new MysqlDataSourceConfig().mysqlSqlSessionFactory(dataSource,
                new MybatisPlusConfig().mybatisPlusInterceptor());
        // Spring normally performs mapper scanning; this fixture invokes the factory directly.
        for (Class<?> mapper : List.of(UserMapper.class, RiskExecutionConfigMapper.class, StrategyConfigMapper.class,
                PaperTradingPositionMapper.class, PaperTradingTradeMapper.class)) {
            if (!factory.getConfiguration().hasMapper(mapper)) factory.getConfiguration().addMapper(mapper);
        }
        session = new SqlSessionTemplate(factory);
    }

    @BeforeEach
    void createSyntheticOwner() {
        var now = DateTimeUtil.nowUtc();
        user = User.builder().tenantId(1L).username("identity-" + UUID.randomUUID())
                .passwordHash("synthetic-unused").status(1).createdAt(now).updatedAt(now).build();
        assertEquals(1, session.getMapper(UserMapper.class).insert(user));
        authenticate(user.getTenantId(), user.getId(), "USER");
    }

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"linkusdt", "link_usdt", "link/usdt", "LINK-USDT"})
    void riskPolicyRoundTripsUnderTheCanonicalMarketIdentity(String input) {
        var mapper = session.getMapper(RiskExecutionConfigMapper.class);
        var service = new RiskConfigService(mapper, List.of());
        String version = "identity-" + UUID.randomUUID();
        RiskExecutionConfig saved = service.saveConfig(user.getTenantId(), user.getId(),
                Map.of("symbol", input, "riskPct", "0.25", "configVersion", version));

        assertEquals("LINK-USDT", mapper.selectById(saved.getId()).getSymbol());
        var restarted = new RiskConfigService(mapper, List.of());
        var resolved = restarted.resolve(user.getTenantId(), user.getId(), "LINK-USDT", null, null);
        assertEquals(version, resolved.configVersion());
        assertEquals(0.25d, resolved.riskPct());
    }

    @Test
    void strategyCreateAndLookupShareTheSameKnownQuoteAndSeparatorRules() {
        var mapper = session.getMapper(StrategyConfigMapper.class);
        var symbols = mock(SymbolConfigService.class);
        when(symbols.getCollectableSymbols()).thenReturn(List.of(SymbolConfig.builder().symbol("ETH-USDC").build()));
        var service = new StrategyServiceImpl(mapper, symbols);
        var request = StrategyDTO.builder().strategyName("identity-" + UUID.randomUUID())
                .strategyType("PRICE_SPIKE").symbols("ethusdc, ETH_USDC, eth/usdc")
                .parameters(Map.of("threshold", 5, "timeWindow", 60)).enabled(true).build();
        StrategyConfig saved = service.createStrategy(request);

        assertEquals("ETH-USDC", mapper.selectById(saved.getId()).getSymbols());
        var restarted = new StrategyServiceImpl(mapper, symbols);
        for (String alias : List.of("ethusdc", "eth_usdc", "eth/usdc", "ETH-USDC")) {
            assertTrue(restarted.getStrategiesBySymbol(alias).stream().anyMatch(row -> row.getId().equals(saved.getId())), alias);
        }
    }

    @Test
    void persistedExposureLimitsControlDecisionsAndKnownZeroPositionCanPass() {
        AccountPositionProvider observed = new AccountPositionProvider() {
            @Override
            public String providerType() {
                return "NATIVE_TEST_ACCOUNT";
            }

            @Override
            public AccountSnapshot getSnapshot(Long tenantId, Long userId, String symbol) {
                return new AccountSnapshot(true, providerType(), new BigDecimal("10000"), BigDecimal.ZERO, Map.of());
            }
        };
        var service = new RiskConfigService(session.getMapper(RiskExecutionConfigMapper.class), List.of(observed));
        RiskExecutionConfig saved = service.saveConfig(user.getTenantId(), user.getId(), Map.of(
                "symbol", "BTC-USDT", "riskPct", "1", "accountProvider", observed.providerType(),
                "exposureWarnPct", "10", "exposureLimitPct", "15"));
        var first = service.resolve(user.getTenantId(), user.getId(), "BTC-USDT", null, null);
        var signal = Map.<String, Object>of("status", "STRONG_CONFLUENCE", "signal", "BUY",
                "dominantDirection", "BULLISH", "confidence", 80, "riskFlags", List.of());
        var blocked = RealtimeRiskDecisionEngine.decide("BTC-USDT", new BigDecimal("100"),
                signal, first.policy(), first.accountSnapshot());
        assertEquals("BLOCK", ((Map<?, ?>) blocked.get("preTradeGate")).get("status"));
        assertEquals("NO_TRADE", blocked.get("action"));

        service.saveConfig(user.getTenantId(), user.getId(), Map.of("id", saved.getId(),
                "symbol", "BTC-USDT", "riskPct", "1", "accountProvider", observed.providerType(),
                "exposureWarnPct", "60", "exposureLimitPct", "80"));
        var restarted = new RiskConfigService(session.getMapper(RiskExecutionConfigMapper.class), List.of(observed));
        var updated = restarted.resolve(user.getTenantId(), user.getId(), "BTC-USDT", null, null);
        assertEquals(0, updated.policy().exposureLimitPct().compareTo(new BigDecimal("80")));
        var allowed = RealtimeRiskDecisionEngine.decide("BTC-USDT", new BigDecimal("100"),
                signal, updated.policy(), updated.accountSnapshot());
        assertEquals("READY", allowed.get("decisionStatus"));
        assertEquals("OPEN_LONG", allowed.get("action"));
        assertEquals("PASS", ((Map<?, ?>) allowed.get("preTradeGate")).get("status"));
    }

    @Test
    void unavailablePolicyTableIsNotAnEmptyPolicyAndCanRecover() {
        var service = new RiskConfigService(session.getMapper(RiskExecutionConfigMapper.class), List.of());
        String version = "native-" + UUID.randomUUID();
        service.saveConfig(user.getTenantId(), user.getId(), Map.of("symbol", "BTC-USDT", "configVersion", version));
        var jdbc = new JdbcTemplate(session.getSqlSessionFactory().getConfiguration().getEnvironment().getDataSource());
        jdbc.execute("RENAME TABLE risk_execution_configs TO risk_execution_configs_unavailable");
        try {
            assertThrows(DataAccessException.class,
                    () -> service.resolve(user.getTenantId(), user.getId(), "BTC-USDT", null, null));
        } finally {
            jdbc.execute("RENAME TABLE risk_execution_configs_unavailable TO risk_execution_configs");
        }
        assertEquals(version, service.resolve(user.getTenantId(), user.getId(), "BTC-USDT", null, null).configVersion());
    }

    @Test
    void accountScopedReadsAndWritesUsePersistedTenantOwnerAndDeletionState() {
        long tenant = user.getTenantId();
        long owner = user.getId();
        var positions = session.getMapper(PaperTradingPositionMapper.class);
        String own = insertPaperAccount(positions, tenant, owner, PaperTradingPersistenceService.STATUS_RUNNING);
        String peer = insertPaperAccount(positions, tenant, owner + 1, PaperTradingPersistenceService.STATUS_RUNNING);
        String shared = insertPaperAccount(positions, tenant, null, PaperTradingPersistenceService.STATUS_RUNNING);
        String foreign = insertPaperAccount(positions, tenant + 1, owner, PaperTradingPersistenceService.STATUS_RUNNING);
        String deleted = insertPaperAccount(positions, tenant, owner, PaperTradingPersistenceService.STATUS_DELETED);
        var persistence = new PaperTradingPersistenceService(
                positions, session.getMapper(PaperTradingTradeMapper.class), new ObjectMapper());
        var clickHouse = mock(JdbcTemplate.class);
        when(clickHouse.query(anyString(), anyResultSetExtractor(), org.mockito.ArgumentMatchers.eq(tenant))).thenAnswer(invocation -> {
            ResultSetExtractor<?> extractor = invocation.getArgument(1);
            return extractor.extractData(mock(ResultSet.class));
        });
        var kpi = new CognitionKpiQueryService(new FeedbackKpiQuery(clickHouse),
                new AgentExperienceKpiQuery(clickHouse), new DecisionQualityKpiQuery(clickHouse),
                new PaperTradingKpiQuery(clickHouse), persistence);

        assertEquals(Set.of(own, shared), listedAccountIds(persistence));
        assertAccountUnavailable(() -> persistence.stopAccount(peer));
        assertAccountUnavailable(() -> persistence.deleteAccount(peer));
        var visible = kpi.query(accountFilters(own.toUpperCase(Locale.ROOT), shared.toUpperCase(Locale.ROOT)));
        assertEquals(own, visible.getPaperTradingScopeAccountId());
        assertEquals(shared, visible.getDecisionQualityScopeAccountId());
        clearInvocations(clickHouse);
        assertAccountHidden(kpi, accountFilters(peer, null));
        assertAccountHidden(kpi, accountFilters(own, deleted));
        verifyNoInteractions(clickHouse);

        authenticate(tenant, owner, "ADMIN");
        assertEquals(Set.of(own, shared), listedAccountIds(persistence));
        assertAccountUnavailable(() -> persistence.stopAccount(foreign));
        assertAccountUnavailable(() -> persistence.deleteAccount(foreign));
        assertEquals(peer, kpi.query(accountFilters(null, peer)).getDecisionQualityScopeAccountId());
        clearInvocations(clickHouse);
        assertAccountHidden(kpi, accountFilters(foreign, null));
        assertAccountHidden(kpi, accountFilters(null, foreign));
        verifyNoInteractions(clickHouse);

        authenticate(tenant, owner, "OPS");
        assertEquals(Set.of(own, shared), listedAccountIds(persistence));
        assertAccountUnavailable(() -> persistence.loadEngineForUpdate(deleted));
        assertAccountHidden(kpi, accountFilters(peer, null));
        verifyNoInteractions(clickHouse);

        for (String protectedAccount : List.of(peer, foreign)) {
            var row = positions.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<PaperTradingPosition>()
                    .eq(PaperTradingPosition::getAccountId, protectedAccount));
            assertEquals(PaperTradingPersistenceService.STATUS_RUNNING, row.getStatus());
        }
    }

    @Test
    void accountCreationRejectsTheDeletedWinnerOfTheSourceUniquenessRace() {
        String runId = UUID.randomUUID().toString().replace("-", "");
        var positions = session.getMapper(PaperTradingPositionMapper.class);
        var persistence = new PaperTradingPersistenceService(
                positions, session.getMapper(PaperTradingTradeMapper.class), new ObjectMapper());
        var backtests = mock(BacktestRunPersistenceService.class);
        var service = new PaperTradingService(persistence, mock(PaperTradingFeedService.class), backtests);
        when(backtests.loadAccessibleSuccessfulSource(runId)).thenAnswer(call -> {
            // 在首次查找无记录后，模拟另一个请求完成创建和删除，唯一键仍由该账户持有。
            assertEquals(1, positions.insert(PaperTradingPosition.builder()
                    .accountId(UUID.randomUUID().toString().replace("-", ""))
                    .tenantId(user.getTenantId()).userId(user.getId()).symbol("BTC-USDT").strategyType("MANUAL")
                    .initialCash(BigDecimal.TEN).status(PaperTradingPersistenceService.STATUS_DELETED)
                    .sourceBacktestRunId(runId).sourceOwnerKey("USER:" + user.getId()).build()));
            var params = BacktestParams.builder().symbol("BTC-USDT").strategyType("MANUAL").interval("1m")
                    .initialCash(BigDecimal.TEN).feeRate(BigDecimal.ZERO).slippageBps(0)
                    .positionSize(BigDecimal.ONE).build();
            return new BacktestRunPersistenceService.BacktestRunSource(runId, params, "fixture", "fixture");
        });
        BusinessException raced = assertThrows(BusinessException.class, () -> service.startFromBacktestRun(runId));
        assertEquals(BizCode.RESOURCE_CONFLICT.getCode(), raced.getBizCode());
        BusinessException existing = assertThrows(BusinessException.class, () -> service.startFromBacktestRun(runId));
        assertEquals(BizCode.RESOURCE_CONFLICT.getCode(), existing.getBizCode());
        verify(backtests, times(1)).loadAccessibleSuccessfulSource(runId);
    }

    private static Set<String> listedAccountIds(PaperTradingPersistenceService persistence) {
        return persistence.listAccessibleAccounts(1, 20).getRecords().stream()
                .map(PaperTradingAccountSummary::getAccountId).collect(Collectors.toSet());
    }

    private static void assertAccountUnavailable(org.junit.jupiter.api.function.Executable action) {
        assertEquals(BizCode.BACKTEST_RUN_NOT_FOUND.getCode(), assertThrows(BusinessException.class, action).getBizCode());
    }

    private void authenticate(long tenant, long accountOwner, String role) {
        var authentication = new UsernamePasswordAuthenticationToken(user.getUsername(), null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        authentication.setDetails(AuthContext.builder().tenantId(tenant).userId(accountOwner)
                .username(user.getUsername()).roles(List.of(role)).build());
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    private static String insertPaperAccount(
            PaperTradingPositionMapper positions, long tenant, Long owner, String status) {
        String account = UUID.randomUUID().toString().replace("-", "");
        assertEquals(1, positions.insert(PaperTradingPosition.builder().accountId(account)
                .tenantId(tenant).userId(owner).symbol("BTC-USDT").strategyType("MANUAL")
                .initialCash(BigDecimal.TEN).status(status).build()));
        return account;
    }

    private static CognitionKpiQueryRequest accountFilters(String paper, String decision) {
        return new CognitionKpiQueryRequest("BTC-USDT",
                new CognitionKpiQueryRequest.PaperTradingFilters(null, null, null, null, paper),
                new CognitionKpiQueryRequest.DecisionQualityFilters(null, null, null, null, null, null, decision));
    }

    private static void assertAccountHidden(CognitionKpiQueryService kpi, CognitionKpiQueryRequest scope) {
        BusinessException failure = assertThrows(BusinessException.class, () -> kpi.query(scope));
        assertEquals(BizCode.BACKTEST_RUN_NOT_FOUND.getCode(), failure.getBizCode());
    }
}
