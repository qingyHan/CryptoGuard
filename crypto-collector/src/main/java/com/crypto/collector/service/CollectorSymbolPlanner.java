package com.crypto.collector.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Pure symbol planning helpers for connection grouping and source coverage tracking.
 */
final class CollectorSymbolPlanner {

    private CollectorSymbolPlanner() {
    }

    /**
     * 一个交易所的采集计划（该约束，采集与融合共用）：显式白名单是采集范围的安全边界；映射表可能含尚未上线的候选
     * 品种，不能覆盖白名单；只有未配置任何交易对时，才取映射表给出的集合。
     */
    static List<String> plannedSymbols(List<String> configured, Supplier<List<String>> mapping) {
        if (configured != null && !configured.isEmpty()) {
            return configured;
        }
        List<String> mapped = mapping.get();
        return mapped == null ? List.of() : mapped;
    }

    static List<List<String>> partitionSymbols(List<String> symbols, int batchSize) {
        int size = Math.max(1, batchSize);
        List<String> normalized = new ArrayList<>();
        if (symbols != null) {
            for (String symbol : symbols) {
                if (symbol == null) {
                    continue;
                }
                String trimmed = symbol.trim();
                if (!trimmed.isEmpty() && !normalized.contains(trimmed)) {
                    normalized.add(trimmed);
                }
            }
        }
        if (normalized.isEmpty()) {
            return List.of();
        }
        List<List<String>> groups = new ArrayList<>();
        for (int i = 0; i < normalized.size(); i += size) {
            groups.add(List.copyOf(normalized.subList(i, Math.min(normalized.size(), i + size))));
        }
        return List.copyOf(groups);
    }

    static List<String> resolveReconnectGroup(String symbol, List<String> activeSymbols, int batchSize) {
        return resolveGroupForSymbol(symbol, partitionSymbols(activeSymbols, batchSize));
    }

    static List<String> resolveGroupForSymbol(String symbol, List<List<String>> groups) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        for (List<String> group : groups) {
            if (group.contains(symbol)) {
                return group;
            }
        }
        return List.of(symbol);
    }

    static Set<String> buildTrackedSymbolsSnapshot(
            Collection<String> okxSymbols,
            Collection<String> bybitSymbols,
            Collection<String> binanceSymbols,
            Function<String, String> binanceStdResolver) {
        LinkedHashSet<String> tracked = new LinkedHashSet<>();
        addAllNormalized(tracked, okxSymbols, Function.identity());
        addAllNormalized(tracked, bybitSymbols, BinanceEndpointManager::normalizeToStdSymbol);
        addAllNormalized(tracked, binanceSymbols, symbol -> {
            String resolved = binanceStdResolver == null ? null : binanceStdResolver.apply(symbol);
            if (resolved != null && !resolved.isBlank()) {
                return resolved;
            }
            return BinanceEndpointManager.normalizeToStdSymbol(symbol);
        });
        return tracked;
    }

    private static void addAllNormalized(
            Set<String> target,
            Collection<String> symbols,
            Function<String, String> normalizer) {
        if (target == null || symbols == null || symbols.isEmpty() || normalizer == null) {
            return;
        }
        for (String symbol : symbols) {
            String normalized = normalizer.apply(symbol);
            if (normalized != null && !normalized.isBlank()) {
                target.add(normalized);
            }
        }
    }
}
