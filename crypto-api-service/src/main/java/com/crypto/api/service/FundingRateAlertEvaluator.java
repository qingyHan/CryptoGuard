package com.crypto.api.service;

import com.crypto.api.config.FundingRateProperties;
import com.crypto.api.dto.FundingRateSnapshot;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertLifecycleStatus;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 资金费率符号翻转、极值和基差越限的确定性判定器。 */
@Component
public class FundingRateAlertEvaluator {

    private final FundingRateProperties properties;

    public FundingRateAlertEvaluator(FundingRateProperties properties) {
        this.properties = properties;
    }

    public List<AlertRecord> evaluate(FundingRateSnapshot previous, FundingRateSnapshot current) {
        if (current == null) {
            return List.of();
        }
        List<AlertRecord> alerts = new ArrayList<>(2);
        AlertRecord fundingAlert = fundingAlert(previous, current);
        if (fundingAlert != null) {
            alerts.add(fundingAlert);
        }
        AlertRecord basisAlert = basisAlert(current);
        if (basisAlert != null) {
            alerts.add(basisAlert);
        }
        return List.copyOf(alerts);
    }

    private AlertRecord fundingAlert(FundingRateSnapshot previous, FundingRateSnapshot current) {
        BigDecimal absoluteRate = current.fundingRate().abs();
        boolean extreme = absoluteRate.compareTo(properties.getFundingWarningRate()) >= 0;
        boolean signFlip = previous != null
                && previous.fundingRate() != null
                && previous.fundingRate().signum() != 0
                && current.fundingRate().signum() != 0
                && previous.fundingRate().signum() != current.fundingRate().signum()
                && previous.fundingRate().abs().compareTo(properties.getSignFlipMinAbsRate()) >= 0
                && absoluteRate.compareTo(properties.getSignFlipMinAbsRate()) >= 0;
        if (!extreme && !signFlip) {
            return null;
        }
        AlertSeverity severity = absoluteRate.compareTo(properties.getFundingCriticalRate()) >= 0
                ? AlertSeverity.CRITICAL
                : AlertSeverity.HIGH;
        List<String> signals = new ArrayList<>(2);
        if (signFlip) {
            signals.add("SIGN_FLIP");
        }
        if (extreme) {
            signals.add("EXTREME_RATE");
        }
        Map<String, Object> metadata = baseMetadata(current);
        metadata.put("fundingSignals", List.copyOf(signals));
        if (previous != null && previous.fundingRate() != null) {
            metadata.put("previousFundingRate", previous.fundingRate());
        }
        return alert(current, AlertType.FUNDING_RATE_ANOMALY, severity,
                "资金费率异常: " + String.join(",", signals), metadata);
    }

    private AlertRecord basisAlert(FundingRateSnapshot current) {
        BigDecimal absoluteBasisRate = current.basisRate().abs();
        if (absoluteBasisRate.compareTo(properties.getBasisWarningRate()) < 0) {
            return null;
        }
        AlertSeverity severity = absoluteBasisRate.compareTo(properties.getBasisCriticalRate()) >= 0
                ? AlertSeverity.CRITICAL
                : AlertSeverity.HIGH;
        Map<String, Object> metadata = baseMetadata(current);
        metadata.put("basisDirection", current.basisRate().signum() >= 0 ? "PREMIUM" : "DISCOUNT");
        return alert(current, AlertType.BASIS_ANOMALY, severity, "永续期现基差异常", metadata);
    }

    private Map<String, Object> baseMetadata(FundingRateSnapshot current) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("exchange", current.exchange());
        metadata.put("exchangeSymbol", current.exchangeSymbol());
        metadata.put("bucketTime", current.bucketTime().toString());
        metadata.put("fundingIntervalHours", current.fundingIntervalHours());
        metadata.put("fundingRate", current.fundingRate());
        metadata.put("annualizedRate", current.annualizedRate());
        metadata.put("markPrice", current.markPrice());
        metadata.put("indexPrice", current.indexPrice());
        metadata.put("basis", current.basis());
        metadata.put("basisRate", current.basisRate());
        metadata.put("source", current.source());
        metadata.put("provenance", "OBSERVED");
        return metadata;
    }

    private AlertRecord alert(FundingRateSnapshot current, AlertType type, AlertSeverity severity,
                              String message, Map<String, Object> metadata) {
        LocalDateTime triggerTime = current.observedAt();
        String stableKey = current.exchange() + ':' + current.stdSymbol() + ':'
                + current.bucketTime() + ':' + type.name();
        return AlertRecord.builder()
                .alertId("funding-" + UUID.nameUUIDFromBytes(stableKey.getBytes(StandardCharsets.UTF_8)))
                .alertType(type)
                .symbol(current.stdSymbol())
                .severity(severity)
                .triggerTime(triggerTime)
                .currentPrice(current.markPrice())
                .message(message)
                .metadata(Map.copyOf(metadata))
                .sourceExchange(current.exchange())
                .lifecycleStatus(AlertLifecycleStatus.OPEN)
                .fingerprint("funding:" + type.name() + ':' + current.exchange() + ':' + current.stdSymbol())
                .dedupCount(1)
                .firstSeenAt(triggerTime)
                .lastSeenAt(triggerTime)
                .routingChannel(severity == AlertSeverity.CRITICAL ? "priority" : "realtime")
                .isRead(false)
                .createdAt(triggerTime)
                .updatedAt(triggerTime)
                .build();
    }
}
