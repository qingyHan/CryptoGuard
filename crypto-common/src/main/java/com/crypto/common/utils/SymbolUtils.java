package com.crypto.common.utils;

import java.util.Locale;

/**
 * 交易对符号标准化工具类。
 * <p>
 * 统一将各交易所的原始符号格式转换为标准格式 {@code BASE-QUOTE}（例如 {@code BTC-USDT}）。
 * 所有 WebSocket 客户端和服务层应使用此类，避免重复实现。
 * </p>
 *
 */
public final class SymbolUtils {

    private SymbolUtils() {
        // 工具类，禁止实例化
    }

    /**
     * 将原始交易对符号标准化为 {@code BASE-QUOTE} 格式。
     * <ul>
     *   <li>{@code - / _} 分隔符统一为 {@code -}</li>
     *   <li>以 {@code USDT / USDC / BTC / ETH / BUSD / TUSD / DAI} 等知名计价币结尾的进行拆分</li>
     *   <li>无法识别的直接返回大写形式</li>
     * </ul>
     *
     * @param raw 原始交易对符号，如 {@code btcusdt}、{@code BTC-USDT}、{@code ETHBTC}
     * @return 标准化后的符号，如 {@code BTC-USDT}；输入为 {@code null} 或空串时返回原值
     */
    public static String normalizeSymbol(String raw) {
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT).replace('_', '-').replace('/', '-');

        // 已经是标准格式
        if (upper.contains("-")) {
            return upper;
        }

        // 按长度降序匹配知名计价币
        String[] knownQuotes = {"USDT", "USDC", "BUSD", "TUSD", "DAI", "BTC", "ETH"};
        for (String quote : knownQuotes) {
            if (upper.endsWith(quote) && upper.length() > quote.length()) {
                return upper.substring(0, upper.length() - quote.length()) + "-" + quote;
            }
        }

        return upper;
    }

    /**
     * 将标准符号（{@code BTC-USDT}）转换为无分隔符的原始格式（{@code BTCUSDT}）。
     *
     * @param symbol 标准符号
     * @return 无分隔符的大写符号
     */
    public static String toRawSymbol(String symbol) {
        if (symbol == null) {
            return "";
        }
        return symbol.replace("-", "").replace("_", "").replace("/", "").toUpperCase(Locale.ROOT);
    }
}
