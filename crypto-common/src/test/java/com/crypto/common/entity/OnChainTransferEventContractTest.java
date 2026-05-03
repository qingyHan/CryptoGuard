package com.crypto.common.entity;

import com.crypto.common.constants.KafkaTopics;
import com.crypto.common.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OnChainTransferEventContractTest {

    @Test
    void shouldRoundTripExternalOnChainTransferPayload() {
        OnChainTransferEvent event = OnChainTransferEvent.builder()
                .chain("ethereum")
                .txHash("0xabc123")
                .logIndex(7)
                .asset("BTC")
                .stdSymbol("BTC-USDT")
                .fromAddress("0xfrom")
                .toAddress("0xto")
                .fromLabel("whale-wallet")
                .toLabel("exchange-hot-wallet")
                .direction("INFLOW")
                .amount(new BigDecimal("12.34567890"))
                .amountUsd(new BigDecimal("802469.1285"))
                .confidence(new BigDecimal("0.9700"))
                .source("external-fixture")
                .blockTime(LocalDateTime.of(2026, 5, 2, 10, 15, 30))
                .ingestTime(LocalDateTime.of(2026, 5, 2, 10, 16, 5))
                .rawJson("{\"fixture\":true}")
                .build();

        String json = JsonUtil.toJson(event);

        assertNotNull(json);
        assertTrue(json.contains("\"stdSymbol\":\"BTC-USDT\""));
        assertTrue(json.contains("\"blockTime\":\"2026-05-02 10:15:30\""));

        OnChainTransferEvent restored = JsonUtil.fromJson(json, OnChainTransferEvent.class);
        assertNotNull(restored);
        assertEquals("ethereum", restored.getChain());
        assertEquals("BTC-USDT", restored.getStdSymbol());
        assertEquals("INFLOW", restored.getDirection());
        assertEquals(0, new BigDecimal("12.34567890").compareTo(restored.getAmount()));
        assertEquals(0, new BigDecimal("802469.1285").compareTo(restored.getAmountUsd()));
        assertEquals(LocalDateTime.of(2026, 5, 2, 10, 15, 30), restored.getBlockTime());
    }

    @Test
    void shouldKeepOnChainTopicMarkedAsExternalAcceptanceContract() {
        KafkaTopics.TopicContract contract = KafkaTopics.contracts().stream()
                .filter(item -> KafkaTopics.CRYPTO_ONCHAIN_TRANSFERS.equals(item.topic()))
                .findFirst()
                .orElseThrow();

        assertEquals("v1.onchain-transfer", contract.schemaVersion());
        assertEquals(KafkaTopics.TopicLifecycle.EXTERNAL_ACCEPTANCE, contract.lifecycle());
        assertFalse(contract.requiresRuntimeFlow());
        assertTrue(contract.producers().contains("ExternalOnChainSource"));
        assertTrue(contract.consumers().contains("ExternalOnChainEtl"));
    }
}
