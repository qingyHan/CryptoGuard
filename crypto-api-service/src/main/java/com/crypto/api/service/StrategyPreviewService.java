package com.crypto.api.service;

import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.common.entity.KlineData;
import com.crypto.common.exception.DataValidationException;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 策略预览（FR-42）：在最近 {@code hours} 小时的 1m K 线上按收盘价回放策略，用引擎同一组判定函数与 5 分钟冷却，
 * 数出会触发几次。只读；窗口 1–24 小时。回放的是 K 线收盘，引擎在线时按实时价约每分钟判定一次，两者可能略有出入。
 */
@Service
public class StrategyPreviewService {

    public static final int MAX_HOURS = 24;
    private static final int MAX_HIT_TIMES = 100;

    /** 一次回放的结果。{@code complete} 为 false 时，窗口内有分钟缺 K 线或缺判定所需的回看数据。 */
    public record Preview(String symbol, String strategyType, int hours, LocalDateTime from, LocalDateTime to,
            int bars, int hits, List<LocalDateTime> hitTimes, boolean complete, String basis) {
    }

    private final ClickHouseRepository clickHouseRepository;
    private final Supplier<LocalDateTime> clock;

    @Autowired
    public StrategyPreviewService(ClickHouseRepository clickHouseRepository) {
        this(clickHouseRepository, DateTimeUtil::nowUtc);
    }

    StrategyPreviewService(ClickHouseRepository clickHouseRepository, Supplier<LocalDateTime> clock) {
        this.clickHouseRepository = clickHouseRepository;
        this.clock = clock;
    }

    public Preview preview(String strategyType, String symbol, Map<String, Object> parameters, int hours) {
        List<StrategyParameterRules.Problem> problems = new ArrayList<>(StrategyParameterRules.check(strategyType, parameters));
        String normalized = symbol == null || symbol.isBlank() ? null : SymbolUtils.normalizeSymbol(symbol.trim());
        if (normalized == null || normalized.isBlank() || "*".equals(normalized)) {
            problems.add(new StrategyParameterRules.Problem("symbol", "REQUIRED", "预览需要一个具体的交易对"));
        }
        if (hours < 1 || hours > MAX_HOURS) {
            problems.add(new StrategyParameterRules.Problem("hours", "OUT_OF_RANGE",
                    "hours 须在 1 到 " + MAX_HOURS + " 之间，收到：" + hours));
        }
        if (!problems.isEmpty()) {
            throw new DataValidationException("Invalid strategy preview: " + problems.stream()
                    .map(problem -> problem.field() + " " + problem.message())
                    .collect(Collectors.joining("；")));
        }
        String type = strategyType.trim().toUpperCase(Locale.ROOT);
        StrategyParameterRules.Values values = StrategyParameterRules.values(type, parameters).orElseThrow();

        LocalDateTime to = clock.get().truncatedTo(ChronoUnit.MINUTES);
        LocalDateTime from = to.minusHours(hours);
        int lookback = lookbackBars(type, values);
        List<KlineData> bars = clickHouseRepository.queryCanonicalKlineData(normalized, "1m",
                from.minusMinutes(lookback), to, hours * 60 + lookback + 1).stream()
                .filter(bar -> bar.getOpenTime() != null && bar.getOpenTime().isBefore(to))
                .sorted(Comparator.comparing(KlineData::getOpenTime))
                .toList();
        return replay(type, normalized, hours, from, to, values, bars, lookback);
    }

    private static int lookbackBars(String type, StrategyParameterRules.Values values) {
        return switch (type) {
            case "PRICE_SPIKE", "PRICE_DROP" -> values.whole("timeWindow");
            case "VOLUME_ANOMALY", "VOLUME_ALERT" -> StrategyTriggers.volumeBaselineBars(values.whole("baseWindow"));
            default -> 0;
        };
    }

    private Preview replay(String type, String symbol, int hours, LocalDateTime from, LocalDateTime to,
            StrategyParameterRules.Values values, List<KlineData> bars, int lookback) {
        Map<LocalDateTime, KlineData> byOpen = new HashMap<>();
        for (KlineData bar : bars) {
            byOpen.put(bar.getOpenTime(), bar);
        }
        List<LocalDateTime> hitTimes = new ArrayList<>();
        int evaluated = 0;
        int hits = 0;
        boolean complete = true;
        LocalDateTime coolUntil = null;
        for (int index = 0; index < bars.size(); index++) {
            KlineData bar = bars.get(index);
            if (bar.getOpenTime().isBefore(from)) {
                continue;
            }
            evaluated++;
            Boolean fired = fires(type, values, bars, byOpen, index, lookback);
            if (fired == null) {
                complete = false;
                continue;
            }
            LocalDateTime at = bar.getOpenTime().plusMinutes(1);
            if (fired && (coolUntil == null || !at.isBefore(coolUntil))) {
                hits++;
                coolUntil = at.plus(StrategyTriggers.COOLDOWN);
                if (hitTimes.size() < MAX_HIT_TIMES) {
                    hitTimes.add(at);
                }
            }
        }
        if (evaluated < hours * 60) {
            complete = false;
        }
        return new Preview(symbol, type, hours, from, to, evaluated, hits, List.copyOf(hitTimes), complete,
                "1m 收盘价回放，冷却 " + StrategyTriggers.COOLDOWN.toMinutes() + " 分钟");
    }

    /** 这根 K 线是否触发；判定所需的数据缺失时为 null。 */
    private static Boolean fires(String type, StrategyParameterRules.Values values, List<KlineData> bars,
            Map<LocalDateTime, KlineData> byOpen, int index, int lookback) {
        KlineData bar = bars.get(index);
        return switch (type) {
            case "PRICE_SPIKE", "PRICE_DROP" -> {
                KlineData earlier = byOpen.get(bar.getOpenTime().minusMinutes(values.whole("timeWindow")));
                BigDecimal change = earlier == null ? null : StrategyTriggers.changePercent(bar.getClose(), earlier.getClose());
                if (change == null) {
                    yield null;
                }
                yield "PRICE_SPIKE".equals(type)
                        ? StrategyTriggers.priceSpikes(change, values.decimal("threshold"))
                        : StrategyTriggers.priceDrops(change, values.decimal("threshold"));
            }
            case "VOLUME_ANOMALY", "VOLUME_ALERT" -> {
                if (index < lookback || positive(bar.getVolume()) == null) {
                    yield null;
                }
                List<BigDecimal> baseline = bars.subList(index - lookback, index).stream()
                        .map(KlineData::getVolume)
                        .map(StrategyPreviewService::positive)
                        .filter(Objects::nonNull)
                        .toList();
                BigDecimal ratio = StrategyTriggers.volumeRatio(positive(bar.getVolume()), baseline);
                yield ratio == null ? null : StrategyTriggers.volumeAnomalous(ratio, values.decimal("multiplier"));
            }
            default -> {
                BigDecimal amount = positive(bar.getQuoteVolume());
                if (amount == null && positive(bar.getVolume()) != null && positive(bar.getClose()) != null) {
                    amount = bar.getVolume().multiply(bar.getClose());
                }
                yield amount == null ? null
                        : StrategyTriggers.whaleTrade(amount, BigDecimal.valueOf(values.decimal("minAmount")));
            }
        };
    }

    private static BigDecimal positive(BigDecimal value) {
        return value != null && value.compareTo(BigDecimal.ZERO) > 0 ? value : null;
    }
}
