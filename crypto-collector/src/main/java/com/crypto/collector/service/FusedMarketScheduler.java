package com.crypto.collector.service;

import com.crypto.collector.config.BinanceProperties;
import com.crypto.collector.config.BybitProperties;
import com.crypto.collector.config.OkxApiProperties;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Periodically refreshes fused market prices from per-source Redis state.
 *
 * <p>
 * This keeps the fused-price cache hot without recomputing on every single
 * trade event, which is a better fit for the current single-node deployment.
 * </p>
 */
@Slf4j
@Service
public class FusedMarketScheduler {

    private final FusionPriceEngine fusionPriceEngine;
    private final SymbolMappingClient symbolMappingClient;
    private final OkxApiProperties okxApiProperties;
    private final BinanceProperties binanceProperties;
    private final BybitProperties bybitProperties;
    private final CollectorLeadershipCoordinator leadershipCoordinator;

    @Value("${collector.fusion.enabled:true}")
    private boolean enabled;

    public FusedMarketScheduler(FusionPriceEngine fusionPriceEngine,
                                SymbolMappingClient symbolMappingClient,
                                OkxApiProperties okxApiProperties,
                                BinanceProperties binanceProperties,
                                BybitProperties bybitProperties,
                                CollectorLeadershipCoordinator leadershipCoordinator) {
        this.fusionPriceEngine = fusionPriceEngine;
        this.symbolMappingClient = symbolMappingClient;
        this.okxApiProperties = okxApiProperties;
        this.binanceProperties = binanceProperties;
        this.bybitProperties = bybitProperties;
        this.leadershipCoordinator = leadershipCoordinator;
    }

    @Scheduled(
            fixedDelayString = "${collector.fusion.refresh-interval-ms:1000}",
            initialDelayString = "${collector.fusion.initial-delay-ms:1000}")
    public void refreshFusedPrices() {
        if (!enabled || !leadershipCoordinator.isLeadershipActive()) {
            return;
        }
        Set<String> symbols = resolveStandardSymbols();
        if (symbols.isEmpty()) {
            return;
        }

        int activeSymbols = 0;
        for (String symbol : symbols) {
            try {
                if (fusionPriceEngine.updateFusedMarketState(symbol) > 0) {
                    activeSymbols++;
                }
            } catch (Exception ex) {
                log.warn("Refresh fused market state failed for {}: {}", symbol, ex.getMessage());
            }
        }

        if (log.isDebugEnabled()) {
            log.debug("Refreshed fused market states: configuredSymbols={}, activeSymbols={}",
                    symbols.size(), activeSymbols);
        }
    }

    /**
     * 只融合实际采集计划里的交易对（N-16）：与 DataCollectorService 同一规则（CollectorSymbolPlanner.plannedSymbols）。
     * 此前加上目录里的全部活跃交易对，未采集的那些在来源健康里永远「降级」，全局覆盖率失真。
     */
    private Set<String> resolveStandardSymbols() {
        Set<String> symbols = new LinkedHashSet<>();
        addAll(symbols, CollectorSymbolPlanner.plannedSymbols(okxApiProperties.getSymbols(),
                () -> symbolMappingClient.getSourceSymbols("okx")));
        if (binanceProperties.isEnabled()) {
            addAll(symbols, CollectorSymbolPlanner.plannedSymbols(binanceProperties.getSymbols(),
                    () -> symbolMappingClient.getSourceSymbols("binance")));
        }
        if (bybitProperties.isEnabled()) {
            addAll(symbols, CollectorSymbolPlanner.plannedSymbols(bybitProperties.getSymbols(),
                    () -> symbolMappingClient.getSourceSymbols("bybit")));
        }
        return symbols;
    }

    private void addAll(Set<String> target, List<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            String normalized = SymbolUtils.normalizeSymbol(value);
            if (normalized != null && !normalized.isBlank()) {
                target.add(normalized);
            }
        }
    }
}
