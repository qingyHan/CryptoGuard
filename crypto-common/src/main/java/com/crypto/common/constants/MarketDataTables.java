package com.crypto.common.constants;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 部署 SQL 维护的物理 K 线表和正式特征读取视图。 */
public final class MarketDataTables {

    public static final String LEGACY_KLINES = "kline_data";
    public static final String SOURCE_BINDING = "market_data_source_binding";
    public static final String FEATURE_FACTS = "ads_feature_snapshot_1m";
    public static final String FEATURE_PUBLICATIONS = "ads_feature_publication";
    public static final String FEATURE_CURRENT = "v_ads_feature_snapshot_current";
    public static final String FEATURE_AS_OF = "v_ads_feature_snapshot_at";
    private static final Map<String, String> KLINES = Map.of(
            "1m", "dws_kline_1m", "5m", "dws_kline_5m",
            "15m", "dws_kline_15m", "1h", "dws_kline_1h");
    private static final Set<String> KLINE_TABLES = Set.copyOf(KLINES.values());

    private MarketDataTables() {
    }

    public static Optional<String> canonicalKlineTable(String timeframe) {
        return Optional.ofNullable(timeframe).map(KLINES::get);
    }

    public static Optional<String> canonicalKlineReadTable(String timeframe) {
        return canonicalKlineTable(timeframe).map(table -> "1m".equals(timeframe) ? table : "v_" + table + "_current");
    }

    public static Set<String> canonicalKlineTables() {
        return KLINE_TABLES;
    }

    /** 只追加的行情事实通过显式收敛视图解释。 */
    public static Optional<String> currentView(String physicalTable) {
        if (FEATURE_FACTS.equals(physicalTable)) return Optional.of(FEATURE_CURRENT);
        return KLINES.entrySet().stream().filter(entry -> !"1m".equals(entry.getKey())
                && entry.getValue().equals(physicalTable)).findFirst()
                .flatMap(entry -> canonicalKlineReadTable(entry.getKey()));
    }
}
