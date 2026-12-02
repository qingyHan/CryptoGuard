package com.crypto.api.service;

import com.crypto.api.config.MybatisPlusConfig;
import com.crypto.api.config.MysqlDataSourceConfig;
import com.crypto.api.dto.StrategyDTO;
import com.crypto.api.entity.RiskExecutionConfig;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.entity.User;
import com.crypto.api.repository.RiskExecutionConfigMapper;
import com.crypto.api.repository.StrategyConfigMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.security.AuthContext;
import com.crypto.api.service.impl.StrategyServiceImpl;
import com.crypto.api.service.risk.RiskConfigService;
import com.crypto.common.utils.DateTimeUtil;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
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
        for (Class<?> mapper : List.of(UserMapper.class, RiskExecutionConfigMapper.class, StrategyConfigMapper.class)) {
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
        var authentication = new UsernamePasswordAuthenticationToken(user.getUsername(), null, List.of());
        authentication.setDetails(AuthContext.builder().tenantId(user.getTenantId()).userId(user.getId())
                .username(user.getUsername()).roles(List.of("USER")).build());
        SecurityContextHolder.getContext().setAuthentication(authentication);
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
}
