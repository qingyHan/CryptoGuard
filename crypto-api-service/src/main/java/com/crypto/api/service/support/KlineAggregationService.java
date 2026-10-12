package com.crypto.api.service.support;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * K线聚合服务
 * <p>
 * 将 1 分钟 K 线数据聚合为任意周期 (5m / 15m / 30m / 1h / 4h / 1d)。
 * </p>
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

        String normalizedInterval = normalizeInterval(interval);
        int minutesPerBar = getMinutesPerBar(normalizedInterval);
        if (minutesPerBar <= 0) {
            log.warn("不支持的K线周期: {}", interval);
            return Collections.emptyList();
        }

        int safeLimit = limit == null || limit <= 0 ? 100 : Math.min(limit, 1000);
        // 以时间桶而不是返回行数决定分组；多取一个桶，避免首尾边界的稀疏分钟导致结果不足。
        int minuteLimit = Math.min(100_000, safeLimit * minutesPerBar + minutesPerBar * 2);
        List<KlineData> minuteData = clickHouseRepository.queryCanonicalKlineData(
                symbol, "1m", startTime, endTime, minuteLimit);

        if (minuteData.isEmpty()) {
            log.debug("没有1分钟K线数据可供聚合: symbol={}", symbol);
            return Collections.emptyList();
        }

        // 仓储可能返回不可变列表或异常行；先统一清洗再排序，确保聚合契约稳定且安全。
        List<KlineData> validMinutes = minuteData.stream()
                .filter(Objects::nonNull)
                .filter(kline -> kline.getOpenTime() != null)
                .sorted(Comparator.comparing(KlineData::getOpenTime))
                .toList();

        Map<LocalDateTime, List<KlineData>> buckets = new TreeMap<>();
        for (KlineData kline : validMinutes) {
            LocalDateTime bucketStart = bucketStart(kline.getOpenTime(), minutesPerBar);
            buckets.computeIfAbsent(bucketStart, ignored -> new ArrayList<>()).add(kline);
        }

        List<KlineData> aggregatedList = new ArrayList<>(buckets.size());
        for (Map.Entry<LocalDateTime, List<KlineData>> entry : buckets.entrySet()) {
            List<KlineData> group = entry.getValue();
            group.sort(Comparator.comparing(KlineData::getOpenTime));
            KlineData aggregated = aggregateGroup(group, normalizedInterval);
            if (aggregated != null) {
                // 统一输出桶起点；稀疏分钟不会被错误地拼入下一个时间段。
                aggregated.setOpenTime(entry.getKey());
                aggregatedList.add(aggregated);
            }
        }

        aggregatedList.sort(Comparator.comparing(KlineData::getOpenTime).reversed());
        if (aggregatedList.size() > safeLimit) {
            aggregatedList = aggregatedList.subList(0, safeLimit);
        }

        log.debug("K线聚合完成: symbol={}, interval={}, 原始数据={}条, 聚合后={}条",
                symbol, normalizedInterval, validMinutes.size(), aggregatedList.size());

        return aggregatedList;
    }

    private LocalDateTime bucketStart(LocalDateTime time, int minutesPerBar) {
        long epochMinutes = time.toEpochSecond(ZoneOffset.UTC) / 60L;
        long bucketMinutes = Math.floorDiv(epochMinutes, minutesPerBar) * minutesPerBar;
        return LocalDateTime.ofEpochSecond(bucketMinutes * 60L, 0, ZoneOffset.UTC);
    }

    /**
     * 将一组1分钟K线聚合为一根目标周期K线
     */
    KlineData aggregateGroup(List<KlineData> group, String interval) {
        if (group == null || group.isEmpty()) {
            return null;
        }

        List<KlineData> completeBars = group.stream()
                .filter(Objects::nonNull)
                .filter(KlineAggregationService::hasCompleteOhlcv)
                .sorted(Comparator.comparing(KlineData::getOpenTime))
                .toList();
        if (completeBars.isEmpty()) {
            return null;
        }

        KlineData first = completeBars.get(0);
        KlineData last = completeBars.get(completeBars.size() - 1);

        BigDecimal open = first.getOpen();
        BigDecimal close = last.getClose();
        BigDecimal high = completeBars.stream()
                .map(KlineData::getHigh)
                .max(Comparator.naturalOrder())
                .orElse(BigDecimal.ZERO);
        BigDecimal low = completeBars.stream()
                .map(KlineData::getLow)
                .min(Comparator.naturalOrder())
                .orElse(BigDecimal.ZERO);
        BigDecimal volume = completeBars.stream()
                .map(KlineData::getVolume)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal quoteVolume = completeBars.stream()
                .map(KlineData::getQuoteVolume)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        int trades = completeBars.stream()
                .map(KlineData::getTrades)
                .filter(Objects::nonNull)
                .mapToInt(Integer::intValue)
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
        if (interval == null) {
            return 0;
        }
        return switch (normalizeInterval(interval)) {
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

    private static String normalizeInterval(String interval) {
        return interval == null ? "" : interval.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean hasCompleteOhlcv(KlineData kline) {
        return kline.getOpenTime() != null
                && kline.getCloseTime() != null
                && kline.getOpen() != null
                && kline.getHigh() != null
                && kline.getLow() != null
                && kline.getClose() != null
                && kline.getVolume() != null
                && kline.getQuoteVolume() != null
                && kline.getTrades() != null
                && kline.getTrades() >= 0;
    }
}
