package com.crypto.common.analytics;

import com.crypto.common.entity.KlineData;
import com.crypto.common.lineage.CanonicalKlineContract;
import com.crypto.common.utils.SymbolUtils;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 实时生产与当前窗口补偿共用的完整特征合同。 */
public final class TechnicalFeatureSnapshotFactory {

    public static final int MIN_REQUIRED_BARS = 30;
    public static final int MODEL_WINDOW_BARS = 120;
    private static final int MAX_LOOKBACK_BARS = 0xFFFF;
    private static final int RSI_PERIOD = 14;
    private static final int FAST_EMA_PERIOD = 12;
    private static final int SLOW_EMA_PERIOD = 26;
    private static final int TREND_EMA_PERIOD = 20;
    private static final BigDecimal TREND_UPPER_RATIO = new BigDecimal("1.0010");
    private static final BigDecimal TREND_LOWER_RATIO = new BigDecimal("0.9990");
    private static final String INDICATOR_SPEC =
            "rsi14|macdRatio=(ema12-ema26)/close|realizedVolatility20=log-return-stddev-ddof0|"
                    + "trendBias";
    private static final String MEASUREMENT_SPEC = "|closed=exclusive-period-end|timezone=UTC"
            + "|candles=decimal8-half-up|features=rsi4,macd6,vol8,ratio10,volatility10"
            + "|identity=technical-feature-identity-v2";
    private static final String MODEL_SPEC = INDICATOR_SPEC + "|window=120" + MEASUREMENT_SPEC;
    public static final String MODEL_FEATURE_SPEC_DIGEST = digest(MODEL_SPEC.getBytes(StandardCharsets.UTF_8));
    private static final ObjectWriter IDENTITY_WRITER = new ObjectMapper().writerFor(Identity.class);
    private static final ObjectWriter PUBLICATION_WRITER = new ObjectMapper().writerFor(PublicationIdentity.class);

    private TechnicalFeatureSnapshotFactory() {
    }

    public static String publicationId(TechnicalFeatureSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "Feature snapshot is required");
        var identity = new PublicationIdentity(snapshot.stdSymbol(), snapshot.timeframe(), snapshot.ts().toString(),
                snapshot.featureVersion(), snapshot.featureSetHash(), snapshot.sourceRevisions().stream().map(Object::toString).toList());
        try {
            return digest(PUBLICATION_WRITER.writeValueAsBytes(identity));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Feature publication identity serialization failed", failure);
        }
    }

    @JsonPropertyOrder({"symbol", "timeframe", "timestamp", "featureVersion", "featureSetHash", "sourceRevisions"})
    private record PublicationIdentity(String symbol, String timeframe, String timestamp,
            String featureVersion, String featureSetHash, List<String> sourceRevisions) {
    }

    public enum Outcome {
        READY, INSUFFICIENT_HISTORY, DISCONTINUOUS_HISTORY, INVALID_INPUT, FUTURE_CLOSE
    }

    public record Result(Outcome outcome, Optional<TechnicalFeatureSnapshot> snapshot) {
        public Result {
            Objects.requireNonNull(outcome);
            Objects.requireNonNull(snapshot);
            if ((outcome == Outcome.READY) != snapshot.isPresent()) {
                throw new IllegalArgumentException("Feature build outcome and snapshot disagree");
            }
        }
    }

    public static int lookbackBars(String timeframe, int configuredLookback) {
        if (timeframeDuration(timeframe) == null || configuredLookback <= 0
                || configuredLookback > MAX_LOOKBACK_BARS) {
            throw new IllegalArgumentException("Feature lookback or timeframe is invalid");
        }
        return "1m".equals(timeframe) ? MODEL_WINDOW_BARS : Math.max(MIN_REQUIRED_BARS, configuredLookback);
    }

    public static String featureVersion(String baseVersion, String timeframe, int configuredLookback) {
        if (baseVersion == null || baseVersion.isBlank()) {
            throw new IllegalArgumentException("Feature version is required");
        }
        int window = lookbackBars(timeframe, configuredLookback);
        String base = baseVersion.trim();
        if ("1m".equals(timeframe)) {
            return base;
        }
        String version = base.endsWith("-1m") ? base.substring(0, base.length() - 2) + timeframe
                : base.contains("-1m-") ? base.replace("-1m-", "-" + timeframe + "-") : base + "." + timeframe;
        return version + ".w" + window;
    }

    public static Result build(List<KlineData> input, String timeframe, int configuredLookback,
            String baseVersion, LocalDateTime calculatedAt) {
        int maximum = lookbackBars(timeframe, configuredLookback);
        String version = featureVersion(baseVersion, timeframe, configuredLookback);
        if (calculatedAt == null) {
            throw new IllegalArgumentException("Feature calculation time is required");
        }
        int minimum = "1m".equals(timeframe) ? MODEL_WINDOW_BARS : MIN_REQUIRED_BARS;
        if (input == null || input.size() < minimum) {
            return unavailable(Outcome.INSUFFICIENT_HISTORY);
        }
        if (input.stream().anyMatch(bar -> bar == null || bar.getOpenTime() == null)) {
            return unavailable(Outcome.INVALID_INPUT);
        }
        List<KlineData> ordered = new ArrayList<>(input);
        ordered.sort(Comparator.comparing(KlineData::getOpenTime));
        Duration step = timeframeDuration(timeframe);
        int start = ordered.size() - 1;
        while (start > 0 && ordered.get(start - 1).getOpenTime().plus(step)
                .equals(ordered.get(start).getOpenTime())) {
            start--;
        }
        if (ordered.size() - start < minimum) {
            return unavailable(Outcome.DISCONTINUOUS_HISTORY);
        }
        List<KlineData> window = new ArrayList<>();
        try {
            for (KlineData bar : ordered.subList(Math.max(start, ordered.size() - maximum), ordered.size())) {
                window.add(CanonicalKlineContract.normalizeMeasurements(bar));
            }
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return unavailable(Outcome.INVALID_INPUT);
        }
        KlineData latest = window.getLast();
        String symbol = SymbolUtils.normalizeSymbol(latest.getSymbol());
        for (KlineData bar : window) {
            if (!bar.isValid() || bar.getClose().signum() <= 0 || bar.getVolume() == null
                    || bar.getVolume().signum() < 0 || bar.getCloseTime() == null
                    || bar.getCloseTime().isBefore(bar.getOpenTime())
                    || bar.getCloseTime().isAfter(bar.getOpenTime().plus(step))
                    || bar.getSourceVersion() == null || bar.getSourceVersion() <= 0
                    || symbol == null || symbol.isBlank()
                    || !symbol.equals(SymbolUtils.normalizeSymbol(bar.getSymbol()))
                    || !timeframe.equals(bar.getInterval())) {
                return unavailable(Outcome.INVALID_INPUT);
            }
            if (bar.getOpenTime().plus(step).isAfter(calculatedAt)) {
                return unavailable(Outcome.FUTURE_CLOSE);
            }
        }
        List<BigDecimal> closes = window.stream().map(KlineData::getClose).toList();
        BigDecimal rsi = TechnicalFeatureSnapshotCalculator.calculateRsi(closes, RSI_PERIOD);
        BigDecimal macd = TechnicalFeatureSnapshotCalculator.calculateMacd(closes, FAST_EMA_PERIOD, SLOW_EMA_PERIOD);
        BigDecimal volatility = TechnicalFeatureSnapshotCalculator.calculateRealizedVolatility(closes, 20);
        if (rsi == null || macd == null || volatility == null) {
            return unavailable(Outcome.INVALID_INPUT);
        }
        rsi = rsi.setScale(4, RoundingMode.HALF_UP);
        BigDecimal ratio = macd.divide(latest.getClose(), 10, RoundingMode.HALF_UP);
        macd = macd.setScale(6, RoundingMode.HALF_UP);
        volatility = volatility.setScale(10, RoundingMode.HALF_UP);
        BigDecimal volume = latest.getVolume().setScale(8, RoundingMode.HALF_UP);
        TechnicalFeatureSnapshot.Trend trend = TechnicalFeatureSnapshot.Trend.valueOf(
                TechnicalFeatureSnapshotCalculator.detectTrend(closes, TREND_EMA_PERIOD,
                        TREND_UPPER_RATIO, TREND_LOWER_RATIO));
        String spec = "1m".equals(timeframe) ? MODEL_FEATURE_SPEC_DIGEST
                : digest((INDICATOR_SPEC + "|window=continuous-tail-" + MIN_REQUIRED_BARS + ".." + maximum
                        + "|timeframe=" + timeframe + MEASUREMENT_SPEC)
                        .getBytes(StandardCharsets.UTF_8));
        LocalDateTime ts = latest.getOpenTime();
        LocalDateTime closedAt = latest.getOpenTime().plus(step);
        LocalDateTime windowStart = window.getFirst().getOpenTime();
        String hash = identity(new Identity("technical-feature-identity-v2", symbol, timeframe, ts.toString(),
                version, windowStart.toString(), closedAt.toString(), Integer.toString(window.size()),
                number(rsi), number(macd), number(volume), number(ratio), number(volatility), trend.name(), spec));
        TechnicalFeatureSnapshot snapshot = new TechnicalFeatureSnapshot(symbol, timeframe, ts, rsi, macd,
                volume, trend, version, windowStart, closedAt, window.size(), hash, ratio, volatility,
                closedAt, calculatedAt, spec, window.reversed().stream().map(KlineData::getSourceVersion).toList());
        return new Result(Outcome.READY, Optional.of(snapshot));
    }

    public static Duration timeframeDuration(String timeframe) {
        if (timeframe == null || !timeframe.matches("[1-9][0-9]*[mhd]")) {
            return null;
        }
        try {
            long count = Long.parseLong(timeframe.substring(0, timeframe.length() - 1));
            return switch (timeframe.charAt(timeframe.length() - 1)) {
                case 'm' -> Duration.ofMinutes(count);
                case 'h' -> Duration.ofHours(count);
                case 'd' -> Duration.ofDays(count);
                default -> throw new IllegalStateException("Validated timeframe has no unit");
            };
        } catch (NumberFormatException | ArithmeticException invalid) {
            return null;
        }
    }

    private static Result unavailable(Outcome outcome) {
        return new Result(outcome, Optional.empty());
    }

    private static String number(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static String identity(Identity identity) {
        try {
            return digest(IDENTITY_WRITER.writeValueAsBytes(identity));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Feature identity serialization failed", failure);
        }
    }

    private static String digest(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is required for feature identity", unavailable);
        }
    }

    @JsonPropertyOrder({"schema", "symbol", "timeframe", "ts", "featureVersion", "windowStart", "closedAt",
            "lookbackBars", "rsi", "macd", "volume", "macdRatio", "volatility", "trend", "specDigest"})
    private record Identity(String schema, String symbol, String timeframe, String ts, String featureVersion,
            String windowStart, String closedAt, String lookbackBars, String rsi, String macd, String volume,
            String macdRatio, String volatility, String trend, String specDigest) {
    }
}
