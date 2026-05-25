package com.crypto.api.cognition.sidecar;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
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
 * 鉴权：通过 {@code X-Internal-Token} 头校验（与 Python 端 JAVA_API_INTERNAL_TOKEN 一致）；
 * 未配置 token 时跳过校验（开发环境）。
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
    private final AlertService alertService;
    private final AlertRecordMapper alertRecordMapper;
    private final String expectedToken;

    public InternalDataController(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            AlertService alertService,
            AlertRecordMapper alertRecordMapper,
            @Value("${cognition.py.internal-token:}") String expectedToken) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.alertService = alertService;
        this.alertRecordMapper = alertRecordMapper;
        this.expectedToken = expectedToken == null ? "" : expectedToken;
    }

    private boolean authorized(HttpServletRequest req) {
        if (expectedToken.isEmpty()) {
            return true; // dev mode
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
            String sql = "SELECT symbol, tx_hash, from_addr, to_addr, value_usd, event_time " +
                    "FROM ods_onchain_transfers " +
                    "WHERE symbol = ? AND event_time BETWEEN ? AND ? " +
                    "ORDER BY value_usd DESC LIMIT 100";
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
            String sql = "SELECT symbol, signal_time, prediction_score, threshold, label, model_version " +
                    "FROM ads_model_signal_1m WHERE symbol = ? AND signal_time <= ? " +
                    "ORDER BY signal_time DESC LIMIT 1";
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
            String sql = "SELECT std_symbol AS symbol, snapshot_time, rsi, macd_hist, ema_short, ema_long, " +
                    "volume_zscore, regime, trust_score " +
                    "FROM ads_feature_snapshot_1m WHERE std_symbol = ? AND snapshot_time <= ? " +
                    "ORDER BY snapshot_time DESC LIMIT 1";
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
            String sql = "SELECT std_symbol AS symbol, snapshot_time, fused_price, " +
                    "spread_bps, depth_score, confidence " +
                    "FROM dws_fused_ticker_1s WHERE std_symbol = ? AND snapshot_time <= ? " +
                    "ORDER BY snapshot_time DESC LIMIT 1";
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql, symbol, parseTs(ts));
            if (rows.isEmpty()) return ResponseEntity.status(404).body(Map.of("error", "no_orderbook"));
            return rows.get(0);
        } catch (Exception e) {
            log.warn("internal/orderbook failed: {}", e.getMessage());
            return ResponseEntity.status(500).body(Map.of("error", e.getMessage()));
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 跨源可疑事件 (3-sigma 偏离信号；由 CrossSourceValidator 写入 ads_dq_diagnosis)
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
                    "SELECT event_time, symbol, source, cause, confidence, " +
                    "suggested_action, evidence_refs " +
                    "FROM ads_dq_diagnosis WHERE symbol = ? AND cause IN ('cross_disagree','latency_spike')");
            List<Object> params = new ArrayList<>();
            params.add(symbol);
            if (start != null && !start.isBlank()) {
                sql.append(" AND event_time >= ?");
                params.add(parseTs(start));
            }
            if (end != null && !end.isBlank()) {
                sql.append(" AND event_time <= ?");
                params.add(parseTs(end));
            }
            sql.append(" ORDER BY event_time DESC LIMIT 100");
            List<Map<String, Object>> rows = clickHouseJdbcTemplate.queryForList(sql.toString(), params.toArray());
            return Map.of("events", rows, "count", rows.size());
        } catch (Exception e) {
            log.warn("internal/suspect failed: {}", e.getMessage());
            return Map.of("events", List.of(), "error", e.getMessage());
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // 案例库召回 (POST: 30 维特征向量 + k → 直接转发到 Java CaseLibraryService)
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
            // 这里复用 pgvector 的 SQL 直接查（与 Java CaseLibraryService 保持一致）
            String pgVec = "[" + String.join(",", list.stream()
                    .map(o -> String.format("%.6f", ((Number) o).doubleValue())).toList()) + "]";
            // 注意：本端只构造 SQL fragment；真正查 PG 由 Python 自己更快。
            // 这里 Java 仍提供一个 fallback 调用入口（如果 Python 自己拿不到 PG 凭据时）。
            return Map.of("note", "use python pgvector client directly for performance; java fallback not yet wired", "vectorEcho", pgVec.substring(0, Math.min(80, pgVec.length())));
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
        // 简化：直接返回 stub 提示，让 Python 知道 Java 端没启用 Flink Mini Job；
        // 真实实现需要注入 CounterfactualReplayService 并触发其 sandbox（避免循环依赖，独立排期）
        return Map.of(
                "baseline", Map.of(),
                "counterfactual", Map.of(),
                "diff", Map.of(),
                "elapsedMs", 0,
                "note", "java replay backend stub; deep integration scheduled in next iteration"
        );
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
