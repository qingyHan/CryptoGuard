package com.crypto.api.service;

import com.crypto.api.websocket.WebSocketPushService;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.entity.ArbitrageAlertEvent;
import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class KafkaConsumerServiceTest {

    @Mock
    private AlertService alertService;

    @Mock
    private StrategyService strategyService;

    @Mock
    private WebSocketPushService webSocketPushService;

    @Mock
    private AlertExplanationService alertExplanationService;

    @Mock
    private Acknowledgment acknowledgment;

    @Test
    void consumeAlertShouldAlsoPushArbitrageWorkbenchPayloadForArbitrageAlert() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        KafkaConsumerService service = new KafkaConsumerService(
                alertService,
                strategyService,
                webSocketPushService,
                mapper,
                alertExplanationService
        );
        AlertRecord alert = AlertRecord.builder()
                .alertId("alert-arb-1")
                .alertType(AlertType.ARBITRAGE_OPPORTUNITY)
                .symbol("BTC-USDT")
                .severity(AlertSeverity.HIGH)
                .triggerTime(LocalDateTime.of(2026, 4, 20, 12, 0))
                .currentPrice(BigDecimal.valueOf(50000))
                .changePercent(BigDecimal.valueOf(0.82))
                .metadata(Map.of(
                        "minExchange", "OKX",
                        "minPrice", BigDecimal.valueOf(49890),
                        "maxExchange", "Binance",
                        "maxPrice", BigDecimal.valueOf(50300),
                        "spreadPct", BigDecimal.valueOf(0.82)))
                .build();
        when(alertService.ingestAlert(org.mockito.ArgumentMatchers.any(AlertRecord.class)))
                .thenAnswer(invocation -> AlertIngestionResult.created(invocation.getArgument(0)));

        service.consumeAlert(mapper.writeValueAsString(alert), acknowledgment);

        verify(webSocketPushService).pushAlert(any(AlertRecord.class));
        verify(webSocketPushService).pushAlertToSymbol(eq("BTC-USDT"), any(AlertRecord.class));
        ArgumentCaptor<ArbitrageAlertEvent> arbitrageCaptor = ArgumentCaptor.forClass(ArbitrageAlertEvent.class);
        verify(webSocketPushService).pushArbitrage(arbitrageCaptor.capture());
        verify(webSocketPushService).pushArbitrageToSymbol(eq("BTC-USDT"), any(ArbitrageAlertEvent.class));
        verify(acknowledgment).acknowledge();
        assertNull(arbitrageCaptor.getValue().getDurationMs());
        assertNull(arbitrageCaptor.getValue().getExchangeCount());
        assertEquals(DateTimeUtil.utcDateTimeToTimestamp(LocalDateTime.of(2026, 4, 20, 12, 0)),
                arbitrageCaptor.getValue().getDetectedAt());
        assertEquals(0, BigDecimal.valueOf(0.0082).compareTo(arbitrageCaptor.getValue().getSpreadPct()));
    }

    @Test
    void consumeAlertShouldSuppressDedupedAlertPush() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        KafkaConsumerService service = new KafkaConsumerService(
                alertService,
                strategyService,
                webSocketPushService,
                mapper,
                alertExplanationService
        );
        AlertRecord alert = AlertRecord.builder()
                .alertId("alert-price-dup")
                .alertType(AlertType.PRICE_SPIKE)
                .symbol("BTC-USDT")
                .severity(AlertSeverity.HIGH)
                .triggerTime(LocalDateTime.of(2026, 4, 20, 12, 0))
                .currentPrice(BigDecimal.valueOf(50000))
                .message("duplicate")
                .build();
        when(alertService.ingestAlert(org.mockito.ArgumentMatchers.any(AlertRecord.class)))
                .thenAnswer(invocation -> AlertIngestionResult.deduped(invocation.getArgument(0)));

        service.consumeAlert(mapper.writeValueAsString(alert), acknowledgment);

        verify(acknowledgment).acknowledge();
        verifyNoInteractions(webSocketPushService);
    }

    @Test
    void consumeArbitrageShouldPushToGeneralAndSymbolTopics() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        KafkaConsumerService service = new KafkaConsumerService(
                alertService,
                strategyService,
                webSocketPushService,
                mapper,
                alertExplanationService
        );
        ArbitrageAlertEvent event = ArbitrageAlertEvent.builder()
                .symbol("BTC-USDT")
                .detectedAt(System.currentTimeMillis())
                .highExchange("Binance")
                .highPrice(BigDecimal.valueOf(50123.45))
                .lowExchange("OKX")
                .lowPrice(BigDecimal.valueOf(49988.12))
                .spreadPct(BigDecimal.valueOf(0.0035))
                .durationMs(6000L)
                .exchangeCount(3)
                .sourceType("independent_job")
                .sourceLabel("独立套利作业")
                .build();

        service.consumeArbitrage(mapper.writeValueAsString(event), acknowledgment);

        verify(webSocketPushService).pushArbitrage(event);
        verify(webSocketPushService).pushArbitrageToSymbol("BTC-USDT", event);
        verify(acknowledgment).acknowledge();
    }

    @Test
    void consumeArbitrageShouldAcknowledgeInvalidPayloadWithoutPush() {
        KafkaConsumerService service = new KafkaConsumerService(
                alertService,
                strategyService,
                webSocketPushService,
                new ObjectMapper(),
                alertExplanationService
        );

        service.consumeArbitrage("{\"detectedAt\":123}", acknowledgment);

        verify(acknowledgment).acknowledge();
        verifyNoInteractions(webSocketPushService);
    }

    @Test
    void consumeDqQuarantineShouldPushToGeneralAndSymbolTopics() throws Exception {
        KafkaConsumerService service = new KafkaConsumerService(
                alertService,
                strategyService,
                webSocketPushService,
                new ObjectMapper(),
                alertExplanationService
        );
        DqRejectedTradeEvent event = DqRejectedTradeEvent.builder()
                .stdSymbol("BTC-USDT")
                .sourceExchange("OKX")
                .sourceSymbol("BTCUSDT")
                .tradeId("t-001")
                .reasonCode("LOW_DQ_SCORE")
                .reasonDetail("dqScore below threshold")
                .quarantinedAt(System.currentTimeMillis())
                .build();

        service.consumeDqQuarantine(new ObjectMapper().writeValueAsString(event), acknowledgment);

        verify(webSocketPushService).pushDqQuarantine(event);
        verify(webSocketPushService).pushDqQuarantineToSymbol("BTC-USDT", event);
        verify(acknowledgment).acknowledge();
    }

    @Test
    void consumeDqQuarantineShouldAcknowledgeInvalidPayloadWithoutPush() {
        KafkaConsumerService service = new KafkaConsumerService(
                alertService,
                strategyService,
                webSocketPushService,
                new ObjectMapper(),
                alertExplanationService
        );

        service.consumeDqQuarantine("{\"reasonCode\":\"LOW_DQ_SCORE\"}", acknowledgment);

        verify(acknowledgment).acknowledge();
        verifyNoInteractions(webSocketPushService);
    }
}
