package com.crypto.api.service.support;

import com.crypto.common.entity.KlineData;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Fixed-horizon decision outcome calculator shared by model and advisory signals.
 */
public class FixedHorizonOutcomeCalculator {

    private static final BigDecimal BPS_MULTIPLIER = new BigDecimal("10000");

    public Optional<FixedHorizonOutcome> evaluate(
            String signal,
            LocalDateTime signalTs,
            int horizonMinutes,
            List<KlineData> horizonKlines,
            double neutralThresholdBps
    ) {
        return evaluate(signal, signalTs, horizonMinutes, horizonKlines, neutralThresholdBps, false);
    }

    public Optional<FixedHorizonOutcome> evaluateFromOpen(
            String signal, LocalDateTime entryTs, int horizonMinutes,
            List<KlineData> horizonKlines, double neutralThresholdBps) {
        return evaluate(signal, entryTs, horizonMinutes, horizonKlines, neutralThresholdBps, true);
    }

    private Optional<FixedHorizonOutcome> evaluate(
            String signal, LocalDateTime signalTs, int horizonMinutes,
            List<KlineData> horizonKlines, double neutralThresholdBps, boolean fromOpen) {
        if (signalTs == null || horizonMinutes <= 0 || horizonKlines == null || horizonKlines.isEmpty()) {
            return Optional.empty();
        }

        LocalDateTime exitTs = signalTs.plusMinutes(horizonMinutes);
        KlineData entry = klineAt(horizonKlines, signalTs);
        KlineData exit = klineAt(horizonKlines, exitTs);
        if (entry == null || exit == null) {
            return Optional.empty();
        }
        BigDecimal entryPrice = fromOpen ? entry.getOpen() : entry.getClose();
        BigDecimal exitPrice = fromOpen ? exit.getOpen() : exit.getClose();
        if (!isUsablePrice(entryPrice) || !isUsablePrice(exitPrice)) {
            return Optional.empty();
        }

        List<KlineData> path = horizonKlines.stream()
                .filter(kline -> kline.getOpenTime() != null)
                .filter(kline -> !kline.getOpenTime().isBefore(signalTs) && !kline.getOpenTime().isAfter(exitTs))
                .filter(kline -> !fromOpen || kline.getOpenTime().isBefore(exitTs))
                .sorted(Comparator.comparing(KlineData::getOpenTime))
                .toList();
        if (path.isEmpty()) {
            return Optional.empty();
        }
        if (fromOpen && (path.size() != horizonMinutes
                || IntStream.range(0, horizonMinutes)
                .anyMatch(index -> !path.get(index).getOpenTime().equals(signalTs.plusMinutes(index))))) {
            return Optional.empty();
        }

        BigDecimal returnBps = computeReturnBps(entryPrice, exitPrice);
        BigDecimal alignedReturnBps = computeAlignedReturnBps(signal, returnBps);
        BigDecimal maxAdverseExcursionBps = computeMaxAdverseExcursionBps(signal, entryPrice, path);
        String outcome = determineOutcome(signal, returnBps, neutralThresholdBps);

        return Optional.of(new FixedHorizonOutcome(
                entryPrice,
                exitPrice,
                returnBps,
                alignedReturnBps,
                maxAdverseExcursionBps,
                outcome
        ));
    }

    private KlineData klineAt(List<KlineData> klines, LocalDateTime ts) {
        return klines.stream()
                .filter(kline -> Objects.equals(kline.getOpenTime(), ts))
                .findFirst()
                .orElse(null);
    }

    private boolean isUsablePrice(BigDecimal price) {
        return price != null && price.compareTo(BigDecimal.ZERO) > 0;
    }

    private BigDecimal computeReturnBps(BigDecimal entryPrice, BigDecimal exitPrice) {
        return exitPrice.subtract(entryPrice)
                .divide(entryPrice, 8, RoundingMode.HALF_UP)
                .multiply(BPS_MULTIPLIER)
                .setScale(4, RoundingMode.HALF_UP);
    }

    private BigDecimal computeAlignedReturnBps(String signal, BigDecimal returnBps) {
        if (returnBps == null) {
            return BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        }
        return switch (normalizeSignal(signal)) {
            case "BUY" -> returnBps;
            case "SELL" -> returnBps.negate().setScale(4, RoundingMode.HALF_UP);
            case "HOLD" -> returnBps.abs().negate().setScale(4, RoundingMode.HALF_UP);
            default -> BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        };
    }

    private BigDecimal computeMaxAdverseExcursionBps(String signal, BigDecimal entryPrice, List<KlineData> path) {
        BigDecimal adversePriceMove = BigDecimal.ZERO;
        String normalizedSignal = normalizeSignal(signal);
        for (KlineData kline : path) {
            BigDecimal high = priceOrClose(kline.getHigh(), kline.getClose());
            BigDecimal low = priceOrClose(kline.getLow(), kline.getClose());
            if ("BUY".equals(normalizedSignal) && isUsablePrice(low)) {
                adversePriceMove = adversePriceMove.max(entryPrice.subtract(low));
            } else if ("SELL".equals(normalizedSignal) && isUsablePrice(high)) {
                adversePriceMove = adversePriceMove.max(high.subtract(entryPrice));
            } else if ("HOLD".equals(normalizedSignal)) {
                if (isUsablePrice(high)) {
                    adversePriceMove = adversePriceMove.max(high.subtract(entryPrice).abs());
                }
                if (isUsablePrice(low)) {
                    adversePriceMove = adversePriceMove.max(low.subtract(entryPrice).abs());
                }
            }
        }
        if (adversePriceMove.compareTo(BigDecimal.ZERO) < 0) {
            adversePriceMove = BigDecimal.ZERO;
        }
        return adversePriceMove
                .divide(entryPrice, 8, RoundingMode.HALF_UP)
                .multiply(BPS_MULTIPLIER)
                .setScale(4, RoundingMode.HALF_UP);
    }

    private BigDecimal priceOrClose(BigDecimal price, BigDecimal close) {
        return price == null ? close : price;
    }

    private String determineOutcome(String signal, BigDecimal returnBps, double neutralThresholdBps) {
        if (returnBps == null) {
            return "NEUTRAL";
        }
        BigDecimal threshold = BigDecimal.valueOf(Math.max(0.0, neutralThresholdBps));
        return switch (normalizeSignal(signal)) {
            case "BUY" -> {
                if (returnBps.compareTo(threshold) >= 0) {
                    yield "HIT";
                }
                if (returnBps.compareTo(threshold.negate()) <= 0) {
                    yield "MISS";
                }
                yield "NEUTRAL";
            }
            case "SELL" -> {
                if (returnBps.compareTo(threshold.negate()) <= 0) {
                    yield "HIT";
                }
                if (returnBps.compareTo(threshold) >= 0) {
                    yield "MISS";
                }
                yield "NEUTRAL";
            }
            case "HOLD" -> returnBps.abs().compareTo(threshold) <= 0 ? "HIT" : "MISS";
            default -> "NEUTRAL";
        };
    }

    private String normalizeSignal(String signal) {
        return signal == null ? "" : signal.trim().toUpperCase(Locale.ROOT);
    }

    public record FixedHorizonOutcome(
            BigDecimal entryPrice,
            BigDecimal exitPrice,
            BigDecimal returnBps,
            BigDecimal alignedReturnBps,
            BigDecimal maxAdverseExcursionBps,
            String outcome
    ) {
    }
}
