package com.crypto.api.cognition.sidecar;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.cognition.sandbox.CounterfactualReplayService;
import com.crypto.common.entity.AlertRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Internal Data API — Python AI Sidecar 回调专用
 * <p>
 * 当 Python 端的 ReAct Tool / Evidence Source 需要读取 Java 业务数据库时，
 * 通过本 Controller 暴露的 /api/internal/* 接口拉取。
 * </p>
 * <p>
     * 鉴权：通过 {@code X-Internal-Token} 头校验（与 Python 端 JAVA_API_INTERNAL_TOKEN 一致）。
 * </p>
 * <p>
 * <b>注意</b>：本接口不对外暴露，应通过 nginx / k8s NetworkPolicy 限制只允许内部容器访问。
 * </p>
 *
 * @author Qingyang Han
 * @since 3.0.0 (Python sidecar migration)
 */
@Slf4j
@RestController
@RequestMapping("/api/internal")
public class InternalDataController {

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final JdbcTemplate pgJdbcTemplate;
    private final AlertService alertService;
    private final AlertRecordMapper alertRecordMapper;
    private final CounterfactualReplayService counterfactualReplayService;
    private final String expectedToken;
    private final boolean allowUnauthenticatedInternalApi;

    public InternalDataController(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            @Qualifier("pgJdbcTemplate") JdbcTemplate pgJdbcTemplate,
            AlertService alertService,
            AlertRecordMapper alertRecordMapper,
            CounterfactualReplayService counterfactualReplayService,
            @Value("${cognition.py.internal-token:}") String expectedToken,
            @Value("${cognition.py.internal-allow-unauthenticated:false}") boolean allowUnauthenticatedInternalApi) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.pgJdbcTemplate = pgJdbcTemplate;
        this.alertService = alertService;
        this.alertRecordMapper = alertRecordMapper;
        this.counterfactualReplayService = counterfactualReplayService;
        this.expectedToken = expectedToken == null ? "" : expectedToken;
        this.allowUnauthenticatedInternalApi = allowUnauthenticatedInternalApi;
    }

    private boolean authorized(HttpServletRequest req) {
        if (expectedToken.isEmpty()) {
            return allowUnauthenticatedInternalApi;
        }
        String got = req.getHeader("X-Internal-Token");
        return expectedToken.equals(got);
    }

    private ResponseEntity<Object> unauthorized() {
        return ResponseEntity.status(401).body(Map.of("error", "internal_token_invalid"));
    }

    // ─────────────────────────────────────────────────────────────────
    // K线
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/kline")
    public Object getKline(
            HttpServletRequest req,
            @RequestParam String symbol,
            @RequestParam(defaultValue = "1m") String tf,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end,
            @RequestParam(defaultValue = "200") int limit) {
        if (!authorized(req)) return unauthorized();
        try {
            StringBuilder sql = new StringBuilder(
                    "SELECT symbol, `interval`, open_time, close_time, open, high, low, close, " +
                    "volume, quote_volume, trades FROM kline_data " +
                    "WHERE symbol = ? AND `interval` = ?");
            List<Object> params = new ArrayList<>();
            params.add(symbol);
            params.add(tf);
            if (start != null && !start.isBlank()) {
                sql.append(" AND open_time >= ?");
                params.add(parseTs(start));
            }
            if (end != null && !end.isBlank()) {
                sql.append(" AND open_time <= ?");
                params.add(parseTs(end));
            }
            sql.append(" ORDER BY open_time DESC LIMIT ?");
            params.add(Math.min(limit, 5000));

            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return Map.of("klines", rows, "count", rows.size());
        } catch (Exception e) {
            log.warn("internal/kline failed: {}", e.getMessage());
            return Map.of("klines", List.of(), "error", e.getMessage());
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 告警列表
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/alerts")
    public Object getAlerts(
            HttpServletRequest req,
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end,
            @RequestParam(defaultValue = "50") int limit) {
        if (!authorized(req)) return unauthorized();
        try {
            LambdaQueryWrapper<AlertRecordPO> q = new LambdaQueryWrapper<>();
            if (symbol != null && !symbol.isBlank()) q.eq(AlertRecordPO::getSymbol, symbol);
            if (start != null && !start.isBlank()) q.ge(AlertRecordPO::getTriggerTime, parseTs(start));
            if (end != null && !end.isBlank()) q.le(AlertRecordPO::getTriggerTime, parseTs(end));
            q.orderByDesc(AlertRecordPO::getTriggerTime);
            q.last("LIMIT " + Math.min(limit, 500));
            List<AlertRecordPO> rows = alertRecordMapper.selectList(q);
            return Map.of("alerts", rows.stream().map(AlertRecordPO::toDTO).toList(), "count", rows.size());
        } catch (Exception e) {
            log.warn("internal/alerts failed: {}", e.getMessage());
            return Map.of("alerts", List.of(), "error", e.getMessage());
        }
    }

    @GetMapping("/alert/{alertId}")
    public Object getAlertById(HttpServletRequest req, @PathVariable String alertId) {
        if (!authorized(req)) return unauthorized();
        try {
            AlertRecord alert = null;
            try {
                Long id = Long.parseLong(alertId);
                alert = alertService.getAlertById(id);
            } catch (NumberFormatException nfe) {
                AlertRecordPO po = alertRecordMapper.selectOne(
                        new LambdaQueryWrapper<AlertRecordPO>().eq(AlertRecordPO::getAlertId, alertId));
                if (po != null) alert = po.toDTO();
            }
            if (alert == null) return ResponseEntity.status(404).body(Map.of("error", "alert_not_found"));
            return alert;
        } catch (Exception e) {
            log.warn("internal/alert/{} failed: {}", alertId, e.getMessage());
            return ResponseEntity.status(500).body(Map.of("error", e.getMessage()));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 套利事件
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/arbitrage")
    public Object getArbitrage(
            HttpServletRequest req,
            @RequestParam String symbol,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end) {
        if (!authorized(req)) return unauthorized();
        try {
            StringBuilder sql = new StringBuilder(
                    "SELECT symbol, exchange_a, exchange_b, spread_pct, alert_time, severity " +
                    "FROM ads_arbitrage_alerts WHERE symbol = ?");
            List<Object> params = new ArrayList<>();
            params.add(symbol);
            if (start != null && !start.isBlank()) {
                sql.append(" AND alert_time >= ?");
                params.add(parseTs(start));
            }
            if (end != null && !end.isBlank()) {
                sql.append(" AND alert_time <= ?");
                params.add(parseTs(end));
            }
            sql.append(" ORDER BY alert_time DESC LIMIT 200");
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return Map.of("events", rows, "count", rows.size());
        } catch (Exception e) {
            log.warn("internal/arbitrage failed: {}", e.getMessage());
            return Map.of("events", List.of(), "error", e.getMessage());
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 链上事件
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/onchain")
    public Object getOnchain(
            HttpServletRequest req,
            @RequestParam String symbol,
            @RequestParam String ts,
            @RequestParam(defaultValue = "300") int windowSec) {
        if (!authorized(req)) return unauthorized();
        try {
            LocalDateTime center = parseTs(ts);
            LocalDateTime lo = center.minusSeconds(windowSec);
            LocalDateTime hi = center.plusSeconds(windowSec);
            String sql = "SELECT std_symbol AS symbol, tx_hash, from_address AS from_addr, " +
                    "to_address AS to_addr, amount_usd AS value_usd, block_time AS event_time, " +
                    "asset, direction, confidence, source " +
                    "FROM dwd_onchain_transfer_norm " +
                    "WHERE std_symbol = ? AND block_time BETWEEN ? AND ? " +
                    "ORDER BY amount_usd DESC LIMIT 100";
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, lo, hi);
            return Map.of("events", rows, "count", rows.size());
        } catch (Exception e) {
            log.warn("internal/onchain failed: {}", e.getMessage());
            return Map.of("events", List.of(), "error", e.getMessage());
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 模型预测
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/model/prediction")
    public Object getModelPrediction(
            HttpServletRequest req,
            @RequestParam String symbol,
            @RequestParam String ts) {
        if (!authorized(req)) return unauthorized();
        try {
            String sql = "SELECT std_symbol AS symbol, ts AS signal_time, score AS prediction_score, " +
                    "signal AS label, model_name, model_version, timeframe, feature_version " +
                    "FROM ads_model_signal_1m WHERE std_symbol = ? AND ts <= ? " +
                    "ORDER BY ts DESC LIMIT 1";
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, parseTs(ts));
            if (rows.isEmpty()) return ResponseEntity.status(404).body(Map.of("error", "no_prediction"));
            return rows.get(0);
        } catch (Exception e) {
            log.warn("internal/model/prediction failed: {}", e.getMessage());
            return ResponseEntity.status(500).body(Map.of("error", e.getMessage()));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 特征快照
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/feature/snapshot")
    public Object getFeatureSnapshot(
            HttpServletRequest req,
            @RequestParam String symbol,
            @RequestParam String ts) {
        if (!authorized(req)) return unauthorized();
        try {
            String sql = "SELECT std_symbol AS symbol, ts AS snapshot_time, rsi, macd AS macd_hist, " +
                    "vol AS volatility, vol AS volume_zscore, trend AS regime, " +
                    "feature_version, source_window_start, source_window_end, lookback_bars, feature_set_hash " +
                    "FROM ads_feature_snapshot_1m WHERE std_symbol = ? AND ts <= ? " +
                    "ORDER BY ts DESC LIMIT 1";
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, parseTs(ts));
            if (rows.isEmpty()) return ResponseEntity.status(404).body(Map.of("error", "no_snapshot"));
            return rows.get(0);
        } catch (Exception e) {
            log.warn("internal/feature/snapshot failed: {}", e.getMessage());
            return ResponseEntity.status(500).body(Map.of("error", e.getMessage()));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 盘口快照
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/orderbook")
    public Object getOrderbookSnapshot(
            HttpServletRequest req,
            @RequestParam String symbol,
            @RequestParam String ts) {
        if (!authorized(req)) return unauthorized();
        try {
            // 直接从 dws_fused_ticker_1s 取最近时点的融合盘口快照；不存在则返回 404
            String sql = "SELECT std_symbol AS symbol, ts AS snapshot_time, fused_price, " +
                    "source_prices, source_weights, confidence " +
                    "FROM dws_fused_ticker_1s WHERE std_symbol = ? AND ts <= ? " +
                    "ORDER BY ts DESC LIMIT 1";
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, parseTs(ts));
            if (rows.isEmpty()) return ResponseEntity.status(404).body(Map.of("error", "no_orderbook"));
            return rows.get(0);
        } catch (Exception e) {
            log.warn("internal/orderbook failed: {}", e.getMessage());
            return ResponseEntity.status(500).body(Map.of("error", e.getMessage()));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 跨源可疑事件 (3-sigma 偏离信号；由 CrossSourceValidator 写入 ads_dq_suspect_events)
    // ─────────────────────────────────────────────────────────────────
    @GetMapping("/suspect")
    public Object getSuspectEvents(
            HttpServletRequest req,
            @RequestParam String symbol,
            @RequestParam(required = false) String start,
            @RequestParam(required = false) String end) {
        if (!authorized(req)) return unauthorized();
        try {
            StringBuilder sql = new StringBuilder(
                    "SELECT event_id, timestamp AS event_time, symbol, suspect_source AS source, " +
                    "'cross_disagree' AS cause, source_median, consensus_median, deviation, stddev, deviation_sigma " +
                    "FROM ads_dq_suspect_events WHERE symbol = ?");
            List<Object> params = new ArrayList<>();
            params.add(symbol);
            if (start != null && !start.isBlank()) {
                sql.append(" AND timestamp >= ?");
                params.add(parseTs(start));
            }
            if (end != null && !end.isBlank()) {
                sql.append(" AND timestamp <= ?");
                params.add(parseTs(end));
            }
            sql.append(" ORDER BY timestamp DESC LIMIT 100");
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return Map.of("events", rows, "count", rows.size());
        } catch (Exception e) {
            log.warn("internal/suspect failed: {}", e.getMessage());
            return Map.of("events", List.of(), "error", e.getMessage());
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 案例库召回 (POST: 30 维特征向量 + k → pgvector)
    // ─────────────────────────────────────────────────────────────────
    @PostMapping("/cases/recall")
    public Object recallCases(
            HttpServletRequest req,
            @RequestBody Map<String, Object> body) {
        if (!authorized(req)) return unauthorized();
        try {
            Object vec = body.get("vector");
            Object kObj = body.getOrDefault("k", 5);
            int k = (kObj instanceof Number) ? ((Number) kObj).intValue() : 5;
            if (!(vec instanceof List<?> list) || list.size() != 30) {
                return ResponseEntity.status(400).body(Map.of("error", "vector_must_be_30_dim"));
            }
            String pgVec = "[" + String.join(",", list.stream()
                    .map(o -> String.format("%.6f", ((Number) o).doubleValue())).toList()) + "]";
            String sql = "SELECT case_id, symbol, trigger_time, event_type, message, " +
                    "post_return_30m, post_return_2h, max_drawdown_30m, max_drawdown_2h, " +
                    "status, created_at, 1.0 - (feature_vector <=> ?::vector) AS similarity " +
                    "FROM cog_case_library WHERE status = 'COMPLETED' " +
                    "ORDER BY feature_vector <=> ?::vector LIMIT ?";
            List<Map<String, Object>> cases = pgJdbcTemplate.queryForList(sql, pgVec, pgVec, Math.min(k, 20));
            return Map.of("cases", cases, "count", cases.size());
        } catch (Exception e) {
            log.warn("internal/cases/recall failed: {}", e.getMessage());
            return Map.of("cases", List.of(), "error", e.getMessage());
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 反事实回放（Counterfactual Replay）— 调 Java CounterfactualReplayService
    // ─────────────────────────────────────────────────────────────────
    @PostMapping("/replay/run")
    public Object runReplay(
            HttpServletRequest req,
            @RequestBody Map<String, Object> body) {
        if (!authorized(req)) return unauthorized();
        long start = System.currentTimeMillis();
        String symbol = Objects.toString(body.getOrDefault("symbol", "BTCUSDT"));
        String targetTime = Objects.toString(body.get("targetTime"), null);
        String txHash = extractReplayTxHash(body);
        if (targetTime == null || targetTime.isBlank()) {
            return ResponseEntity.status(400).body(Map.of("error", "targetTime_required"));
        }
        CounterfactualReplayService.ReplayResult replay =
                counterfactualReplayService.replay(symbol, targetTime, txHash);
        int last = replay.getRealPrices() == null ? -1 : replay.getRealPrices().size() - 1;
        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("timestamps", replay.getTimestamps());
        baseline.put("prices", replay.getRealPrices());
        baseline.put("rsi", replay.getRealRsi());
        Map<String, Object> counterfactual = new LinkedHashMap<>();
        counterfactual.put("prices", replay.getCounterfactualPrices());
        counterfactual.put("rsi", replay.getCounterfactualRsi());
        counterfactual.put("excludedTxHash", replay.getExcludedTxHash());
        counterfactual.put("excludedVolumeUsd", replay.getExcludedVolumeUsd());
        Map<String, Object> diff = new LinkedHashMap<>();
        if (last >= 0) {
            double real = replay.getRealPrices().get(last);
            double cf = replay.getCounterfactualPrices().get(last);
            diff.put("lastPriceDiff", real - cf);
            diff.put("lastPriceDiffPct", cf == 0.0 ? 0.0 : (real - cf) / cf);
        }
        diff.put("narrative", replay.getNarrative());
        return Map.of(
                "baseline", baseline,
                "counterfactual", counterfactual,
                "diff", diff,
                "elapsedMs", System.currentTimeMillis() - start
        );
    }

    @SuppressWarnings("unchecked")
    private static String extractReplayTxHash(Map<String, Object> body) {
        Object direct = body.get("excludeWhaleTxHash");
        if (direct != null) {
            return direct.toString();
        }
        Object tradeIds = body.get("tradeIds");
        if (tradeIds instanceof List<?> list && !list.isEmpty() && list.get(0) != null) {
            return list.get(0).toString();
        }
        Object extra = body.get("extra");
        if (extra instanceof Map<?, ?> map) {
            Object nested = map.get("excludeWhaleTxHash");
            if (nested != null) {
                return nested.toString();
            }
        }
        return "";
    }

    // ─────────────────────────────────────────────────────────────────
    // 帮助方法
    // ─────────────────────────────────────────────────────────────────
    private static LocalDateTime parseTs(String s) {
        try {
            if (s.contains("T")) {
                return LocalDateTime.parse(s.replace("Z", ""), DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            }
            return LocalDateTime.parse(s, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        } catch (Exception e) {
            return LocalDateTime.now(ZoneOffset.UTC);
        }
    }
}
