package com.crypto.cognition.caselib;

import com.crypto.common.entity.KlineData;
import com.crypto.cognition.caselib.model.CaseOutcome;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** 以触发后首个完整分钟开盘为起点，使用同一组 30/120 根已收盘 K 线计算后验。 */
final class CaseOutcomeCalculator {

    static final int SHORT_WINDOW_MINUTES = 30;
    static final int LONG_WINDOW_MINUTES = 120;

    private CaseOutcomeCalculator() {
    }

    /** 输入须已按开盘时间升序；不完整或非法窗口没有可提交的后验。 */
    static Optional<CaseOutcome> calculate(List<KlineData> bars, LocalDateTime trigger, LocalDateTime evaluatedAt) {
        if (trigger == null || evaluatedAt == null || bars == null || bars.size() < LONG_WINDOW_MINUTES) {
            return Optional.empty();
        }
        LocalDateTime start = trigger.truncatedTo(ChronoUnit.MINUTES);
        if (start.isBefore(trigger)) start = start.plusMinutes(1);
        LocalDateTime windowEnd = start.plusMinutes(LONG_WINDOW_MINUTES);
        if (windowEnd.isAfter(evaluatedAt)) return Optional.empty();
        for (int index = 0; index < LONG_WINDOW_MINUTES; index++) {
            KlineData bar = bars.get(index);
            LocalDateTime open = start.plusMinutes(index);
            LocalDateTime end = open.plusMinutes(1);
            if (bar == null || !"1m".equals(bar.getInterval()) || !open.equals(bar.getOpenTime())
                    || bar.getCloseTime() == null || bar.getCloseTime().isBefore(end.minusSeconds(1))
                    || bar.getCloseTime().isAfter(end)) return Optional.empty();
            for (BigDecimal price : Arrays.asList(bar.getOpen(), bar.getClose(), bar.getHigh(), bar.getLow())) {
                if (price == null || price.signum() <= 0 || !Double.isFinite(price.doubleValue())
                        || price.doubleValue() <= 0) return Optional.empty();
            }
            if (bar.getHigh().compareTo(bar.getOpen().max(bar.getClose())) < 0
                    || bar.getLow().compareTo(bar.getOpen().min(bar.getClose())) > 0) return Optional.empty();
        }

        double startPrice = bars.getFirst().getOpen().doubleValue();
        double peak = startPrice;
        double maxDrawdown = 0;
        double shortDrawdown = 0;
        for (int index = 0; index < LONG_WINDOW_MINUTES; index++) {
            KlineData bar = bars.get(index);
            // 同一根分钟线内高低点先后未知，这里保留 OHLC 回撤估计口径。
            peak = Math.max(peak, bar.getHigh().doubleValue());
            maxDrawdown = Math.max(maxDrawdown, (peak - bar.getLow().doubleValue()) / peak);
            if (index == SHORT_WINDOW_MINUTES - 1) shortDrawdown = maxDrawdown;
        }
        double shortReturn = (bars.get(SHORT_WINDOW_MINUTES - 1).getClose().doubleValue() - startPrice) / startPrice;
        double longReturn = (bars.get(LONG_WINDOW_MINUTES - 1).getClose().doubleValue() - startPrice) / startPrice;
        if (!Double.isFinite(shortReturn) || !Double.isFinite(longReturn)) return Optional.empty();
        return Optional.of(new CaseOutcome(shortReturn, longReturn, shortDrawdown, maxDrawdown, windowEnd));
    }
}
