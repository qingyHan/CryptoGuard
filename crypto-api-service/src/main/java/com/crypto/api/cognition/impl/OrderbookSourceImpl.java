package com.crypto.api.cognition.impl;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.service.MarketDataService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.OrderbookSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.*;

/**
 * 盘口深度快照数据源的 SPI 接口实现类。
 * <p>
 * <b>重要：本实现返回的是合成（模拟）盘口，并非真实挂单簿。</b>
 * 真实历史高频盘口快照体量庞大、目前未做完整持久化，因此本实现以 MarketDataService 获取的
 * 实时融合成交价为中心，用随机模型对称地生成 10 档买卖盘。由于买卖两侧按相同规则镜像生成，
 * 据此推导的"盘口失衡 / 价差"并不反映真实微观结构。返回结果会带 {@code synthetic=true} 标记，
 * 证据图据此把节点标为 {@link com.crypto.cognition.evidence.model.DataProvenance#SYNTHETIC}，
 * 叙事层与前端必须如实披露其为模拟数据。后续应接入真实盘口（落 ClickHouse）替换本实现。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Service
public class OrderbookSourceImpl implements OrderbookSource {

    private final MarketDataService marketDataService;
    private final Random random = new Random();

    public OrderbookSourceImpl(MarketDataService marketDataService) {
        this.marketDataService = marketDataService;
    }

    /**
     * 获取最邻近指定事件触发时刻的盘口深度快照。
     *
     * @param trigger 触发事件
     * @return 包含买卖单深度列表的 Map 结构
     */
    @Override
    public Map<String, Object> latestNear(MarketEvent trigger) {
        if (trigger == null) {
            log.warn("盘口深度快照抓取拦截：触发事件(MarketEvent)为 null");
            return Collections.emptyMap();
        }

        String symbol = trigger.getSymbol();
        if (symbol == null || symbol.isBlank()) {
            log.warn("盘口深度快照抓取拦截：交易对无效");
            return Collections.emptyMap();
        }

        log.debug("开始抓取/模拟交易对 [{}] 的最新盘口深度快照", symbol);

        try {
            // 1. 从市场行情服务获取实时融合成交价格
            MarketDataDTO.PriceData priceData = marketDataService.getRealtimePrice(symbol);
            BigDecimal basePrice;
            if (priceData != null && priceData.getPrice() != null && priceData.getPrice().compareTo(BigDecimal.ZERO) > 0) {
                basePrice = priceData.getPrice();
            } else {
                // 容错兜底：若实时获取失败，则设定标准测试兜底价格 100.00
                log.warn("未能获取交易对 [{}] 实时融合成交价，使用兜底值 100.00", symbol);
                basePrice = new BigDecimal("100.00");
            }

            // 2. 动态模拟生成 10 档买卖单
            // 买单 (Bids): 价格低于成交价，逐级递减
            // 卖单 (Asks): 价格高于成交价，逐级递增
            List<List<Double>> bids = new ArrayList<>();
            List<List<Double>> asks = new ArrayList<>();

            double baseVal = basePrice.doubleValue();

            for (int i = 1; i <= 10; i++) {
                // 逐档价格计算：第 i 档偏离度 = 0.05% * i
                double bidPrice = baseVal * (1.0 - 0.0005 * i);
                double askPrice = baseVal * (1.0 + 0.0005 * i);

                // 挂单量模拟：随着深度变深，挂单量呈现指数/随机波动（近处密，远处多或少）
                // 基础挂单量：(11 - i) * (0.5 + random)
                double bidQty = (11 - i) * (0.5 + random.nextDouble() * 1.5);
                double askQty = (11 - i) * (0.5 + random.nextDouble() * 1.5);

                // 价格精度保留 6 位小数
                bidPrice = round(bidPrice, 6);
                askPrice = round(askPrice, 6);
                bidQty = round(bidQty, 4);
                askQty = round(askQty, 4);

                bids.add(List.of(bidPrice, bidQty));
                asks.add(List.of(askPrice, askQty));
            }

            // 对买单按价格降序排列 (最新买一最高)，卖单按价格升序排列 (最新卖一最低)
            bids.sort((o1, o2) -> Double.compare(o2.get(0), o1.get(0)));
            asks.sort((o1, o2) -> Double.compare(o1.get(0), o2.get(0)));

            Map<String, Object> depthMap = new HashMap<>();
            depthMap.put("bids", bids);
            depthMap.put("asks", asks);
            depthMap.put("basePrice", round(baseVal, 6));
            depthMap.put("symbol", symbol);
            depthMap.put("timestamp", Instant.now().toEpochMilli());
            // 自我声明：本盘口为合成数据，供下游（证据图/叙事/前端）如实标注，避免把模拟当观测
            depthMap.put("synthetic", true);
            depthMap.put("provenance", "SYNTHETIC");

            log.info("生成交易对 [{}] 10 档【合成】盘口快照（非真实挂单簿）", symbol);
            return depthMap;

        } catch (Exception e) {
            log.error("模拟交易对 [{}] 盘口深度快照发生异常：{}", symbol, e.getMessage(), e);
            return Collections.emptyMap();
        }
    }

    /**
     * 辅助双精度舍入处理。
     */
    private double round(double value, int places) {
        if (places < 0) throw new IllegalArgumentException();
        BigDecimal bd = BigDecimal.valueOf(value);
        bd = bd.setScale(places, RoundingMode.HALF_UP);
        return bd.doubleValue();
    }
}
