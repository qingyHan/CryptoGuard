package com.crypto.api.service.support;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * K线聚合服务
 * <p>
 * 将 1 分钟 K 线数据聚合为任意周期 (5m / 15m / 30m / 1h / 4h / 1d)。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class KlineAggregationService {

    private final ClickHouseRepository clickHouseRepository;

    public KlineAggregationService(ClickHouseRepository clickHouseRepository) {
        this.clickHouseRepository = clickHouseRepository;
    }

    /**
     * 从 1 分钟 K 线数据聚合成目标周期
     *
     * @param symbol    交易对
     * @param interval  目标周期 (5m, 15m, 1h, 1d)
     * @param startTime 开始时间
     * @param endTime   结束时间
     * @param limit     限制数量
     * @return 聚合后的K线列表
     */
    public List<KlineData> aggregate(String symbol, String interval,
                                     LocalDateTime startTime, LocalDateTime endTime, Integer limit) {

        int minutesPerBar = getMinutesPerBar(interval);
        if (minutesPerBar <= 0) {
            log.warn("不支持的K线周期: {}", interval);
            return Collections.emptyList();
        }

        int minuteLimit = limit * minutesPerBar + minutesPerBar;
        List<KlineData> minuteData = clickHouseRepository.queryCanonicalKlineData(
                symbol, "1m", startTime, endTime, minuteLimit);

        if (minuteData.isEmpty()) {
            log.debug("没有1分钟K线数据可供聚合: symbol={}", symbol);
            return Collections.emptyList();
        }

        minuteData.sort(Comparator.comparing(KlineData::getOpenTime));

        List<KlineData> aggregatedList = new ArrayList<>();

        for (int i = 0; i < minuteData.size(); i += minutesPerBar) {
            int endIdx = Math.min(i + minutesPerBar, minuteData.size());
            List<KlineData> group = minuteData.subList(i, endIdx);

            if (group.size() < minutesPerBar && i + minutesPerBar < minuteData.size()) {
                continue;
            }

            KlineData aggregated = aggregateGroup(group, interval);
            if (aggregated != null) {
                aggregatedList.add(aggregated);
            }
        }

        aggregatedList.sort(Comparator.comparing(KlineData::getOpenTime).reversed());
        if (aggregatedList.size() > limit) {
            aggregatedList = aggregatedList.subList(0, limit);
        }

        log.debug("K线聚合完成: symbol={}, interval={}, 原始数据={}条, 聚合后={}条",
                symbol, interval, minuteData.size(), aggregatedList.size());

        return aggregatedList;
    }

    /**
     * 将一组1分钟K线聚合为一根目标周期K线
     */
    KlineData aggregateGroup(List<KlineData> group, String interval) {
        if (group == null || group.isEmpty()) {
            return null;
        }

        KlineData first = group.get(0);
        KlineData last = group.get(group.size() - 1);

        BigDecimal open = first.getOpen();
        BigDecimal close = last.getClose();
        BigDecimal high = group.stream()
                .map(KlineData::getHigh)
                .max(Comparator.naturalOrder())
                .orElse(BigDecimal.ZERO);
        BigDecimal low = group.stream()
                .map(KlineData::getLow)
                .min(Comparator.naturalOrder())
                .orElse(BigDecimal.ZERO);
        BigDecimal volume = group.stream()
                .map(KlineData::getVolume)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal quoteVolume = group.stream()
                .map(KlineData::getQuoteVolume)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        int trades = group.stream()
                .mapToInt(KlineData::getTrades)
                .sum();

        return KlineData.builder()
                .symbol(first.getSymbol())
                .interval(interval)
                .openTime(first.getOpenTime())
                .closeTime(last.getCloseTime())
                .open(open)
                .high(high)
                .low(low)
                .close(close)
                .volume(volume)
                .quoteVolume(quoteVolume)
                .trades(trades)
                .insertTime(DateTimeUtil.nowUtc())
                .build();
    }

    /**
     * 获取每根K线包含的分钟数
     */
    public int getMinutesPerBar(String interval) {
        return switch (interval) {
            case "1m" -> 1;
            case "5m" -> 5;
            case "15m" -> 15;
            case "30m" -> 30;
            case "1h" -> 60;
            case "4h" -> 240;
            case "1d" -> 1440;
            default -> 0;
        };
    }
}
