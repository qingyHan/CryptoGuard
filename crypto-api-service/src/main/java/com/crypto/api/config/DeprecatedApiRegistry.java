package com.crypto.api.config;

import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.util.pattern.PathPatternParser;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Single source for legacy API routes that are in a controlled deprecation window.
 */
@Component
public class DeprecatedApiRegistry {

    private static final ZonedDateTime DEFAULT_SUNSET_AT =
            ZonedDateTime.of(2026, 9, 5, 0, 0, 0, 0, ZoneOffset.UTC);
    private static final PathPatternParser PATH_PATTERN_PARSER = new PathPatternParser();

    private final List<DeprecatedApiEndpoint> endpoints = List.of(
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/arbitrage/opportunities",
                    "/api/arbitrage/opportunities",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "arbitrage"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/market/price",
                    "/api/market/price",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "market"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/market/kline",
                    "/api/market/kline",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "market"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/market/list",
                    "/api/market/list",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "market"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/market/overview",
                    "/api/market/overview",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "market"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/market/spread",
                    "/api/market/spread",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "market"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/backtests/runs",
                    "/api/backtests/runs",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "backtests"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/backtests/runs/{runId}",
                    "/api/backtests/runs/{runId}",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "backtests"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/backtests/runs/{runId}/trades",
                    "/api/backtests/runs/{runId}/trades",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "backtests"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/backtests/runs/{runId}/equity",
                    "/api/backtests/runs/{runId}/equity",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "backtests"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/backtest/macd",
                    "/api/backtests/runs",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "backtests"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/backtest/rsi",
                    "/api/backtests/runs",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "backtests"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/backtest/strategies",
                    "/api/backtests/strategies",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "backtests"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/factors",
                    "/api/analysis/factors",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/backtest/runs/recent",
                    "/api/analysis/backtest/runs/recent",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/attribution/{runId}",
                    "/api/analysis/attribution/{runId}",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/anomaly",
                    "/api/analysis/anomaly",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/quality-report",
                    "/api/analysis/quality-report",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/drift",
                    "/api/analysis/drift",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/model/signals",
                    "/api/analysis/model/signals",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/model/drift",
                    "/api/analysis/model/drift",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/model/outcomes",
                    "/api/analysis/model/outcomes",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/model/scorecard",
                    "/api/analysis/model/scorecard",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/model/gate",
                    "/api/analysis/model/gate",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/model/governance",
                    "/api/analysis/model/governance",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/analysis/model/registry/register",
                    "/api/analysis/model/registry/register",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/analysis/model/registry/approve",
                    "/api/analysis/model/registry/approve",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/analysis/model/registry/promote",
                    "/api/analysis/model/registry/promote",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/analysis/model/registry/rollback",
                    "/api/analysis/model/registry/rollback",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/timeframe/confluence",
                    "/api/analysis/timeframe/confluence",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/risk/decision",
                    "/api/analysis/risk/decision",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/onchain/exchange-flow",
                    "/api/analysis/onchain/exchange-flow",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/analysis/dq/quarantine",
                    "/api/analysis/dq/quarantine",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "analysis"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/auth/login",
                    "/api/auth/login",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "auth"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/auth/register",
                    "/api/auth/register",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "auth"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/auth/refresh",
                    "/api/auth/refresh",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "auth"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/auth/logout",
                    "/api/auth/logout",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "auth"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/auth/me",
                    "/api/auth/me",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "auth"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/lineage/nodes",
                    "/api/lineage/nodes",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "lineage"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/lineage/links",
                    "/api/lineage/links",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "lineage"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/lineage/summary",
                    "/api/lineage/summary",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "lineage"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/market/mappings",
                    "/api/market/mappings",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "market"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/admin/storage/overview",
                    "/api/admin/storage/overview",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "admin-storage"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/admin/storage/usage/trend",
                    "/api/admin/storage/usage/trend",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "admin-storage"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/admin/lifecycle/policies",
                    "/api/admin/lifecycle/policies",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "admin-storage"),
            new DeprecatedApiEndpoint(
                    HttpMethod.PUT,
                    "/api/v2/admin/lifecycle/policies/{policyId}",
                    "/api/admin/lifecycle/policies/{policyId}",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "admin-storage"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/admin/lifecycle/jobs/run",
                    "/api/admin/lifecycle/jobs/run",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "admin-storage"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/admin/lifecycle/jobs/{jobId}",
                    "/api/admin/lifecycle/jobs/{jobId}",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "admin-storage"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/admin/symbols/catalog",
                    "/api/admin/symbols/catalog",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "admin-symbols"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/admin/symbols/validate",
                    "/api/admin/symbols/validate",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "admin-symbols"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/admin/symbols/sync",
                    "/api/admin/symbols/sync",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "admin-symbols"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/user/symbols",
                    "/api/user/symbols",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "user"),
            new DeprecatedApiEndpoint(
                    HttpMethod.PUT,
                    "/api/v2/user/symbols",
                    "/api/user/symbols",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "user"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/user/preferences/symbols",
                    "/api/user/preferences/symbols",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "user"),
            new DeprecatedApiEndpoint(
                    HttpMethod.PUT,
                    "/api/v2/user/preferences/symbols",
                    "/api/user/preferences/symbols",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "user"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/user/preferences/symbols/custom",
                    "/api/user/preferences/symbols/custom",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "user"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/user/preferences/symbols/quote-currencies",
                    "/api/user/preferences/symbols/quote-currencies",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "user"),
            new DeprecatedApiEndpoint(
                    HttpMethod.GET,
                    "/api/v2/risk/configs",
                    "/api/risk/configs",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "risk"),
            new DeprecatedApiEndpoint(
                    HttpMethod.POST,
                    "/api/v2/risk/configs",
                    "/api/risk/configs",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "risk"),
            new DeprecatedApiEndpoint(
                    HttpMethod.DELETE,
                    "/api/v2/risk/configs/{id}",
                    "/api/risk/configs/{id}",
                    DEFAULT_SUNSET_AT,
                    "replaced-by-unversioned-resource",
                    "risk"));

    public List<DeprecatedApiEndpoint> endpoints() {
        return endpoints;
    }

    public Optional<DeprecatedApiEndpoint> find(HttpMethod method, String requestPath) {
        if (method == null || requestPath == null || requestPath.isBlank()) {
            return Optional.empty();
        }
        return endpoints.stream()
                .filter(endpoint -> endpoint.method().equals(method))
                .filter(endpoint -> matches(endpoint.legacyPath(), requestPath))
                .findFirst();
    }

    private boolean matches(String legacyPath, String requestPath) {
        if (legacyPath.equals(requestPath)) {
            return true;
        }
        return PATH_PATTERN_PARSER.parse(legacyPath).matches(PathContainer.parsePath(requestPath));
    }
}
