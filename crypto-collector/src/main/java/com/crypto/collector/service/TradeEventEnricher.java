package com.crypto.collector.service;

import com.crypto.common.entity.TradeEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 交易事件数据富化组件
 * <p>
 * 从 {@link DataCollectorService} 抽取的独立组件，负责交易事件的三阶段富化：
 * <ol>
 *   <li><strong>数据源归一化</strong>：将原始 source 统一为小写标识符</li>
 *   <li><strong>符号映射</strong>：将交易所私有符号映射为标准化交易对</li>
 *   <li><strong>数据质量评分</strong>：综合价格、数量、延迟计算 DQ Score</li>
 * </ol>
 *
 * @author Qingyang Han
 * @since 2.0.0
 */
@Slf4j
@Component
public class TradeEventEnricher {

    // ── DQ score latency thresholds & penalties ──
    private static final long DQ_LATENCY_HIGH_MS = 2000L;
    private static final long DQ_LATENCY_MEDIUM_MS = 1000L;
    private static final long DQ_LATENCY_LOW_MS = 500L;
    private static final BigDecimal DQ_PENALTY_HIGH = new BigDecimal("0.30");
    private static final BigDecimal DQ_PENALTY_MEDIUM = new BigDecimal("0.20");
    private static final BigDecimal DQ_PENALTY_LOW = new BigDecimal("0.10");

    private final SymbolMappingClient symbolMappingClient;

    public TradeEventEnricher(SymbolMappingClient symbolMappingClient) {
        this.symbolMappingClient = symbolMappingClient;
    }

    /**
     * 富化交易事件（就地修改）。
     *
     * @param event 原始交易事件
     * @return 是否富化成功（false 表示应丢弃此事件）
     */
    public boolean enrich(TradeEvent event) {
        if (event == null) {
            return false;
        }

        if (event.getEventType() == null || event.getEventType().isBlank()) {
            event.setEventType("trade");
        }

        // Step 1: 数据源归一化
        String source = normalizeSource(event.getSourceExchange());
        event.setSourceExchange(source);

        // Step 2: 符号映射
        String sourceSymbol = event.getSourceSymbol();
        String stdSymbol = symbolMappingClient.mapStdSymbol(source, sourceSymbol);
        if (stdSymbol == null || stdSymbol.isBlank()) {
            stdSymbol = symbolMappingClient.mapStdSymbol(source, event.getSymbol());
        }
        if (stdSymbol != null && !stdSymbol.isBlank()) {
            event.setSymbol(stdSymbol);
        }

        String symbol = event.getSymbol();
        if (symbol == null || symbol.isBlank()) {
            log.warn("Trade event has null symbol after enrichment: {}", event);
            return false;
        }

        // Step 3: 数据质量评分与统一契约元数据
        event.setDqScore(computeDqScore(event));
        event.ensureCanonicalMetadata();
        return true;
    }

    /**
     * 将数据源名称归一化为标准小写标识符：okx / binance / bybit。
     */
    public String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            return "okx";
        }
        String normalized = source.trim().toLowerCase();
        if ("okx".equals(normalized) || "binance".equals(normalized) || "bybit".equals(normalized)) {
            return normalized;
        }
        return "okx";
    }

    /**
     * 计算数据质量评分（0.0000 ~ 1.0000）。
     * <ul>
     *   <li>无效价格/数量 → 0</li>
     *   <li>延迟 &gt; 2s → -0.30</li>
     *   <li>延迟 &gt; 1s → -0.20</li>
     *   <li>延迟 &gt; 0.5s → -0.10</li>
     * </ul>
     */
    public BigDecimal computeDqScore(TradeEvent event) {
        BigDecimal score = BigDecimal.ONE;
        if (event.getPrice() == null || event.getPrice().compareTo(BigDecimal.ZERO) <= 0
                || event.getQuantity() == null || event.getQuantity().compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO;
        }
        long latency = event.getLatencyMs() == null ? 0L : event.getLatencyMs();
        if (latency > DQ_LATENCY_HIGH_MS) {
            score = score.subtract(DQ_PENALTY_HIGH);
        } else if (latency > DQ_LATENCY_MEDIUM_MS) {
            score = score.subtract(DQ_PENALTY_MEDIUM);
        } else if (latency > DQ_LATENCY_LOW_MS) {
            score = score.subtract(DQ_PENALTY_LOW);
        }
        if (score.compareTo(BigDecimal.ZERO) < 0) {
            score = BigDecimal.ZERO;
        }
        return score.setScale(4, RoundingMode.HALF_UP);
    }
}
