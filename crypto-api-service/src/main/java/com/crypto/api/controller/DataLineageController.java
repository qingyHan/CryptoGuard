package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 数据血缘接口
 *
 * <p>返回整个数据管道的节点与边，供前端 DataLineage.vue 渲染。
 * 数据来源于服务端静态配置，与实际部署的组件保持一致，
 * 后续可替换为从 ClickHouse 或元数据服务动态读取。</p>
 */
@RestController
@RequestMapping("/api/v2/lineage")
public class DataLineageController {

    /**
     * 返回节点列表
     *
     * <p>每个节点包含：</p>
     * <ul>
     *   <li>{@code name}     节点显示名称（唯一键）</li>
     *   <li>{@code category} 层级：source / ods / dwd / dws / ads / api</li>
     *   <li>{@code layer}    0–5 数值层级（用于水平布局）</li>
     * </ul>
     */
    @GetMapping("/nodes")
    public ApiResponse<List<Map<String, Object>>> nodes() {
        List<Map<String, Object>> nodes = List.of(
            // Sources (layer 0)
            node("Binance WS",          "source", 0),
            node("OKX WS",              "source", 0),
            node("Bybit WS",            "source", 0),
            // Kafka topics / ODS layer (layer 1)
            node("crypto.trades",       "ods",    1),
            node("crypto.kline",        "ods",    1),
            // Flink jobs / DWD layer (layer 2)
            node("TradeIngestJob",      "dwd",    2),
            node("KlineAggregationJob", "dwd",    2),
            node("DwdEtlJob",           "dwd",    2),
            node("DwdToKlineAggJob",    "dwd",    2),
            node("PriceCepAlertJob",    "dwd",    2),
            // DWS tables (layer 3)
            node("trade_details (CH)",  "dws",    3),
            node("kline_data (CH)",     "dws",    3),
            node("dws_kline_1m",        "dws",    3),
            // ADS tables (layer 4)
            node("ads_feature_snapshot_1m", "ads", 4),
            node("crypto.alerts (Kafka)",   "ads", 4),
            // API service (layer 5)
            node("REST API",        "api", 5),
            node("WebSocket Push",  "api", 5)
        );
        return ApiResponse.success(nodes);
    }

    /**
     * 返回边列表
     *
     * <p>每条边包含：</p>
     * <ul>
     *   <li>{@code source} 源节点 name</li>
     *   <li>{@code target} 目标节点 name</li>
     * </ul>
     */
    @GetMapping("/links")
    public ApiResponse<List<Map<String, Object>>> links() {
        List<Map<String, Object>> links = List.of(
            link("Binance WS",  "crypto.trades"),
            link("OKX WS",      "crypto.trades"),
            link("Bybit WS",    "crypto.trades"),
            link("Binance WS",  "crypto.kline"),
            link("OKX WS",      "crypto.kline"),
            link("Bybit WS",    "crypto.kline"),
            link("crypto.trades", "TradeIngestJob"),
            link("crypto.kline",  "KlineAggregationJob"),
            link("crypto.kline",  "DwdEtlJob"),
            link("crypto.kline",  "DwdToKlineAggJob"),
            link("crypto.kline",  "PriceCepAlertJob"),
            link("TradeIngestJob",      "trade_details (CH)"),
            link("KlineAggregationJob", "kline_data (CH)"),
            link("DwdEtlJob",           "dws_kline_1m"),
            link("DwdToKlineAggJob",    "dws_kline_1m"),
            link("kline_data (CH)",     "ads_feature_snapshot_1m"),
            link("dws_kline_1m",        "ads_feature_snapshot_1m"),
            link("PriceCepAlertJob",    "crypto.alerts (Kafka)"),
            link("kline_data (CH)",     "REST API"),
            link("ads_feature_snapshot_1m", "REST API"),
            link("crypto.alerts (Kafka)",   "WebSocket Push"),
            link("trade_details (CH)",      "REST API")
        );
        return ApiResponse.success(links);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static Map<String, Object> node(String name, String category, int layer) {
        return Map.of("name", name, "category", category, "layer", layer);
    }

    private static Map<String, Object> link(String source, String target) {
        return Map.of("source", source, "target", target);
    }
}
