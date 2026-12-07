package com.crypto.collector.service;

import com.crypto.common.dq.DqScorePolicy;
import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.SymbolUtils;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Pattern;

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
 */
@Slf4j
@Component
public class TradeEventEnricher {

    private static final Pattern CANONICAL_SYMBOL =
            Pattern.compile("^[A-Z0-9]{1,20}-[A-Z0-9]{1,20}$");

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
        if (source == null) {
            log.warn("Trade event has missing or unsupported source exchange; dropping event");
            return false;
        }
        event.setSourceExchange(source);

        // Step 2: 符号映射
        String sourceSymbol = event.getSourceSymbol();
        String stdSymbol = symbolMappingClient.mapStdSymbol(source, sourceSymbol);
        if (stdSymbol == null || stdSymbol.isBlank()) {
            stdSymbol = symbolMappingClient.mapStdSymbol(source, event.getSymbol());
        }
        if (stdSymbol != null && !stdSymbol.isBlank()) {
            event.setSymbol(SymbolUtils.normalizeSymbol(stdSymbol));
        }

        String symbol = SymbolUtils.normalizeSymbol(event.getSymbol());
        if (symbol == null || symbol.isBlank() || !CANONICAL_SYMBOL.matcher(symbol).matches()) {
            log.warn("Trade event has invalid symbol after enrichment: source={}, sourceSymbolPresent={}",
                    source, sourceSymbol != null && !sourceSymbol.isBlank());
            return false;
        }
        event.setSymbol(symbol);

        // Step 3: 数据质量评分与统一契约元数据
        event.setDqScore(computeDqScore(event));
        event.ensureCanonicalMetadata();
        return true;
    }

    /**
     * 将数据源名称归一化为标准小写标识符。未知或缺失来源返回 {@code null}，
     * 绝不能把来源不明的事件伪装成某个交易所。
     */
    public String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            return null;
        }
        String normalized = source.trim().toLowerCase(Locale.ROOT);
        if ("okx".equals(normalized) || "binance".equals(normalized) || "bybit".equals(normalized)) {
            return normalized;
        }
        return null;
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
        return DqScorePolicy.score(event.getPrice(), event.getQuantity(), event.getLatencyMs());
    }
}
