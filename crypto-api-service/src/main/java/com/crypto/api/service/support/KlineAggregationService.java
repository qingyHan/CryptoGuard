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

import static com.crypto.api.dto.MarketDataDTO.KlineQueryRequest.MAX_LIMIT;
import static com.crypto.api.repository.ClickHouseRepository.KLINE_PAGE_SIZE;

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

        int safeLimit = limit == null || limit <= 0 ? 100 : Math.min(limit, MAX_LIMIT);
        int minuteLimit = Math.min(KLINE_PAGE_SIZE, safeLimit * minutesPerBar + minutesPerBar * 2);
        List<KlineData> aggregated = new ArrayList<>(safeLimit);
        Map.Entry<LocalDateTime, List<KlineData>> pending = null;
        LocalDateTime cursor = endTime;
        int inspectedBuckets = 0;
        long sourceRows = 0;
        while (inspectedBuckets < safeLimit) {
            List<KlineData> page = clickHouseRepository.queryCanonicalKlineData(
                    symbol, "1m", startTime, cursor, minuteLimit);
            if (page.isEmpty()) {
                if (pending != null) appendBucket(aggregated, pending, normalizedInterval);
                break;
            }
            List<KlineData> validMinutes = page.stream().filter(Objects::nonNull)
                    .filter(row -> row.getOpenTime() != null).toList();
            if (validMinutes.isEmpty()) {
                throw new IllegalStateException("Kline minute page has no usable timestamps");
            }
            sourceRows += validMinutes.size();
            var buckets = new TreeMap<LocalDateTime, List<KlineData>>(Comparator.reverseOrder());
            if (pending != null) buckets.put(pending.getKey(), pending.getValue());
            pending = null;
            for (KlineData row : validMinutes) {
                buckets.computeIfAbsent(bucketStart(row.getOpenTime(), minutesPerBar), ignored -> new ArrayList<>()).add(row);
            }
            LocalDateTime earliest = validMinutes.stream().map(KlineData::getOpenTime)
                    .min(Comparator.naturalOrder()).orElseThrow();
            boolean more = page.size() >= minuteLimit && (startTime == null || earliest.isAfter(startTime));
            LocalDateTime oldestBucket = bucketStart(earliest, minutesPerBar);
            for (var bucket : buckets.entrySet()) {
                if (more && bucket.getKey().equals(oldestBucket)) {
                    // 不把页边界当桶边界；只携带尚未读完的最早桶，不保留整页分钟。
                    pending = Map.entry(bucket.getKey(), bucket.getValue());
                    continue;
                }
                appendBucket(aggregated, bucket, normalizedInterval);
                if (++inspectedBuckets == safeLimit) break;
            }
            if (!more) break;
            if (cursor != null && !earliest.isBefore(cursor)) {
                throw new IllegalStateException("Kline minute cursor did not move backwards");
            }
            // 源是分钟桶，SQL 上界含端点；向前一秒排除本页最早分钟，避免重复累计。
            cursor = earliest.minusSeconds(1);
        }
        aggregated.sort(Comparator.comparing(KlineData::getOpenTime).reversed());
        log.debug("K线聚合完成: symbol={}, interval={}, 原始数据={}条, 聚合后={}条",
                symbol, normalizedInterval, sourceRows, aggregated.size());
        return aggregated;
    }

    private void appendBucket(List<KlineData> output, Map.Entry<LocalDateTime, List<KlineData>> bucket, String interval) {
        KlineData aggregated = aggregateGroup(bucket.getValue(), interval);
        if (aggregated != null) {
            aggregated.setOpenTime(bucket.getKey());
            output.add(aggregated);
        }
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
