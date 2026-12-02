package com.crypto.api.controller;

import com.crypto.api.config.GlobalExceptionHandler;
import com.crypto.api.config.ModelProperties;
import com.crypto.api.entity.RiskExecutionConfig;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.repository.OnChainAnalyticsRepository;
import com.crypto.api.repository.RiskExecutionConfigMapper;
import com.crypto.api.security.AuthContext;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.AnalysisService;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.LiveFeaturePolicy;
import com.crypto.api.service.ModelGateMonitorService;
import com.crypto.api.service.ModelOutcomeRecommendationService;
import com.crypto.api.service.ModelTrainingGovernanceService;
import com.crypto.api.service.risk.AccountPositionProvider;
import com.crypto.api.service.risk.NoopAccountPositionProvider;
import com.crypto.api.service.risk.RiskConfigService;
import com.crypto.api.service.support.BacktestRunPersistenceService;
import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Actual orchestration, policy and engine through HTTP; only storage and account ports are synthetic. */
class AnalysisRiskDecisionReadContractTest {
    private static final Instant NOW = Instant.parse("2026-12-03T00:01:00Z");
    private final RiskExecutionConfigMapper configs = mock(RiskExecutionConfigMapper.class);
    private final ClickHouseRepository prices = mock(ClickHouseRepository.class);
    private final FeatureModelRepository features = mock(FeatureModelRepository.class);

    @BeforeEach
    void establishOwnerAndMarket() {
        var authentication = new UsernamePasswordAuthenticationToken("risk-owner", null, List.of());
        authentication.setDetails(AuthContext.builder().tenantId(1L).userId(42L).roles(List.of("USER")).build());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        when(prices.queryCanonicalKlineData(eq("BTC-USDT"), eq("1m"), isNull(), isNull(), eq(1)))
                .thenReturn(List.of(KlineData.builder().symbol("BTC-USDT").close(new BigDecimal("100")).build()));
        when(features.queryLatestFeatureSnapshots(List.of("BTC-USDT"))).thenReturn(List.of(
                feature("1m", 1, 58, .6), feature("5m", 5, 61, .8),
                feature("15m", 15, 64, 1.1), feature("1h", 60, 66, 1.4)));
    }

    @AfterEach
    void clearOwner() {
        SecurityContextHolder.clearContext();
    }

    static Stream<Arguments> databaseFailures() {
        return Stream.of(
                Arguments.of(new DataAccessResourceFailureException("private-db-host:3306"), 503),
                Arguments.of(new QueryTimeoutException("private-db-host query timed out"), 504),
                Arguments.of(new InvalidDataAccessResourceUsageException("private-db-host private_table"), 500));
    }

    @ParameterizedTest
    @MethodSource("databaseFailures")
    void databaseFailureCannotBecomeADefaultPolicyDecision(DataAccessException failure, int expectedStatus) throws Exception {
        when(configs.selectOne(any())).thenThrow(failure);

        http().perform(get("/api/analysis/risk/decision").param("symbol", "BTC-USDT"))
                .andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.code").value(expectedStatus))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(content().string(not(containsString("private-db-host"))));
        verifyNoInteractions(prices, features);
    }

    @Test
    void successfulEmptyConfigurationRetainsMarketEvidenceWithoutInventingAnAccount() throws Exception {
        http().perform(get("/api/analysis/risk/decision").param("symbol", "BTC-USDT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.riskConfig.source").value("DEFAULTS"))
                .andExpect(jsonPath("$.data.source.confluenceStatus").value("STRONG_CONFLUENCE"))
                .andExpect(jsonPath("$.data.source.availableCount").value(4))
                .andExpect(jsonPath("$.data.decisionStatus").value("WATCH_ONLY"))
                .andExpect(jsonPath("$.data.action").value("NO_TRADE"))
                .andExpect(jsonPath("$.data.accountSnapshot.available").value(false))
                .andExpect(jsonPath("$.data.preTradeGate.status").value("UNKNOWN"))
                .andExpect(jsonPath("$.data.preTradeGate.allowed").value(false))
                .andExpect(jsonPath("$.data.portfolioRisk.currentExposure").doesNotExist())
                .andExpect(jsonPath("$.data.portfolioRisk.projectedExposure").doesNotExist());
    }

    @Test
    void aLaterSuccessfulReadCanUseTheActualPolicyAndKnownZeroPosition() throws Exception {
        when(configs.selectOne(any())).thenThrow(new DataAccessResourceFailureException("synthetic failure"))
                .thenReturn(RiskExecutionConfig.builder().tenantId(1L).userId(42L).symbol("BTC-USDT")
                        .riskPct(BigDecimal.ONE).accountEquity(new BigDecimal("10000"))
                        .exposureWarnPct(new BigDecimal("60")).exposureLimitPct(new BigDecimal("80"))
                        .accountProvider("TEST_ACCOUNT").configVersion("recovered-policy").enabled(true).build());
        MockMvc mvc = http();
        mvc.perform(get("/api/analysis/risk/decision").param("symbol", "BTC-USDT"))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/analysis/risk/decision").param("symbol", "BTC-USDT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.decisionStatus").value("READY"))
                .andExpect(jsonPath("$.data.action").value("OPEN_LONG"))
                .andExpect(jsonPath("$.data.riskConfig.configVersion").value("recovered-policy"))
                .andExpect(jsonPath("$.data.preTradeGate.status").value("PASS"))
                .andExpect(jsonPath("$.data.preTradeGate.allowed").value(true))
                .andExpect(jsonPath("$.data.portfolioRisk.currentExposure").value(0))
                .andExpect(jsonPath("$.data.portfolioRisk.exposureLimitPct").value(80));
    }

    @Test
    void absentIdentityIsRejectedBeforeReadingAnyBusinessDependency() throws Exception {
        SecurityContextHolder.clearContext();
        http().perform(get("/api/analysis/risk/decision").param("symbol", "BTC-USDT"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(configs, prices, features);
    }

    private MockMvc http() {
        AccountPositionProvider observed = new AccountPositionProvider() {
            @Override
            public String providerType() {
                return "TEST_ACCOUNT";
            }

            @Override
            public AccountSnapshot getSnapshot(Long tenantId, Long userId, String symbol) {
                return new AccountSnapshot(true, providerType(), new BigDecimal("10000"), BigDecimal.ZERO, Map.of());
            }
        };
        var risk = new RiskConfigService(configs, List.of(new NoopAccountPositionProvider(), observed));
        var analysis = new AnalysisService(prices, features, mock(AlertService.class), risk,
                new LiveFeaturePolicy(new ModelProperties(), Clock.fixed(NOW, ZoneOffset.UTC)));
        var controller = new AnalysisAdvancedController(analysis, mock(BacktestRunStore.class),
                mock(BacktestRunPersistenceService.class), mock(OnChainAnalyticsRepository.class),
                mock(ModelOutcomeRecommendationService.class), mock(ModelGateMonitorService.class),
                new ModelProperties(), mock(ModelTrainingGovernanceService.class));
        return MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private static Map<String, Object> feature(String timeframe, long minutes, double rsi, double macd) {
        LocalDateTime close = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC).minusSeconds(1);
        return Map.of("std_symbol", "BTC-USDT", "timeframe", timeframe, "rsi", rsi, "macd", macd,
                "vol", 1000.0d, "trend", "UP", "feature_version", "technical-" + timeframe + "-v1",
                "latest_ts", close.plusSeconds(1).minusMinutes(minutes), "closed_at", close, "available_at", close.plusSeconds(1));
    }
}
