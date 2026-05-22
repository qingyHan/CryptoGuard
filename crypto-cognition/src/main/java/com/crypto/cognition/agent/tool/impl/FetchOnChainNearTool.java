package com.crypto.cognition.agent.tool.impl;

import com.crypto.cognition.agent.model.AgentContext;
import com.crypto.cognition.agent.model.Observation;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.OnChainEventSource;
import com.crypto.common.entity.OnChainTransferEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 抓取智能合约、链上巨鲸充提大额划转记录的智能体工具。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Component
public class FetchOnChainNearTool extends AbstractTool {

    private final OnChainEventSource onChainEventSource;

    public FetchOnChainNearTool(OnChainEventSource onChainEventSource) {
        super(
                "fetch_onchain_near",
                "获取指定交易对在触发时刻附近的链上大额异动事件（如巨鲸大额充提、合约地址转账等）。",
                80,
                500,
                "{" +
                "  \"type\": \"object\"," +
                "  \"properties\": {" +
                "    \"symbol\": {\"type\": \"string\"}," +
                "    \"window_minutes\": {\"type\": \"integer\", \"minimum\": 1, \"maximum\": 120}" +
                "  }," +
                "  \"required\": [\"symbol\", \"window_minutes\"]" +
                "}",
                "{}"
        );
        this.onChainEventSource = onChainEventSource;
    }

    @Override
    public Observation invoke(JsonNode input, AgentContext ctx) {
        String symbol = input.get("symbol").asText();
        int windowMinutes = input.get("window_minutes").asInt();

        // 构造虚拟 MarketEvent 传入 SPI
        MarketEvent trigger = MarketEvent.builder()
                .eventId(ctx.getCorrelationId())
                .symbol(symbol)
                .triggerTime(ctx.getBaseTime())
                .build();

        try {
            List<OnChainTransferEvent> events = onChainEventSource.eventsNear(trigger, Duration.ofMinutes(windowMinutes));
            ArrayNode arrayNode = MAPPER.createArrayNode();
            for (OnChainTransferEvent e : events) {
                ObjectNode node = MAPPER.createObjectNode();
                node.put("chain", e.getChain());
                node.put("txHash", e.getTxHash());
                node.put("logIndex", e.getLogIndex());
                node.put("asset", e.getAsset());
                node.put("stdSymbol", e.getStdSymbol());
                node.put("fromAddress", e.getFromAddress());
                node.put("toAddress", e.getToAddress());
                node.put("fromLabel", e.getFromLabel());
                node.put("toLabel", e.getToLabel());
                node.put("direction", e.getDirection());
                node.put("amount", e.getAmount());
                node.put("amountUsd", e.getAmountUsd());
                node.put("confidence", e.getConfidence());
                node.put("blockTime", e.getBlockTime() != null ? e.getBlockTime().toString() : null);
                node.put("source", e.getSource());
                arrayNode.add(node);
            }
            return success(arrayNode);
        } catch (Exception e) {
            log.error("工具 fetch_onchain_near 执行失败: symbol={}, error={}", symbol, e.getMessage(), e);
            return fail("查询链上转账发生异常: " + e.getMessage());
        }
    }
}
