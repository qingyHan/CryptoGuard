package com.crypto.common.control;

import com.crypto.common.utils.SymbolUtils;
import java.util.List;
import java.util.Locale;

/** 一项明确范围的措施及其原始期限；其他措施的更新不能延长该期限。 */
public record DqRemediationMeasure(
        Kind kind,
        String exchange,
        List<String> suppressedSymbols,
        long issuedAt,
        long expireAt) {
    public enum Kind { SUPPRESS_SYMBOLS, REDUCE_LOAD, PAUSE_EXCHANGE }

    public record Key(Kind kind, String exchange) {}

    public DqRemediationMeasure {
        if (kind == null || exchange == null || suppressedSymbols == null
                || suppressedSymbols.stream().anyMatch(symbol -> symbol == null || symbol.isBlank())
                || issuedAt < 0L || expireAt <= issuedAt) {
            throw new IllegalArgumentException("DQ measure requires a complete scope and finite ordered lifetime");
        }
        exchange = exchange.trim().toUpperCase(Locale.ROOT);
        suppressedSymbols = List.copyOf(suppressedSymbols.stream().map(SymbolUtils::normalizeSymbol).distinct().toList());
        if (kind == Kind.SUPPRESS_SYMBOLS && suppressedSymbols.isEmpty()) {
            throw new IllegalArgumentException("DQ suppression requires at least one symbol");
        }
        if (kind != Kind.SUPPRESS_SYMBOLS && !suppressedSymbols.isEmpty()) {
            throw new IllegalArgumentException("Only DQ symbol suppression carries symbol targets");
        }
        if (kind == Kind.REDUCE_LOAD && !exchange.isEmpty()) {
            throw new IllegalArgumentException("DQ load reduction applies globally");
        }
        if (kind == Kind.PAUSE_EXCHANGE && exchange.isEmpty()) {
            throw new IllegalArgumentException("DQ exchange pause requires an exchange target");
        }
    }

    public Key key() {
        return new Key(kind, exchange);
    }

    public boolean isLive(long now) {
        return expireAt > now;
    }

    public boolean appliesTo(String exchangeId) {
        return exchange.isEmpty() || exchange.equalsIgnoreCase(exchangeId);
    }
}
