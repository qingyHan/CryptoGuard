package com.crypto.flink.cep;

import com.crypto.common.cep.CepRuleDefinition;
import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CepRuleDefinitionTest {

    @Test
    void parseShouldNormalizeSymbolAndCreateStableIdentity() {
        String json = """
                {"ruleName":"drop then volume","symbol":"btcusdt","windowSizeMinutes":5,
                 "steps":[
                   {"patternName":"drop","conditionType":"PRICE_DROP","operator":"GREATER_THAN","value":"2.0"},
                   {"patternName":"volume","conditionType":"VOLUME_ANOMALY","operator":"GREATER_THAN_OR_EQUAL","value":"3"}
                 ]}
                """;

        CepRuleDefinition first = CepRuleDefinition.parse(json);
        CepRuleDefinition second = CepRuleDefinition.parse(json);

        assertEquals("BTC-USDT", first.symbol());
        assertEquals("1m", first.interval());
        assertEquals(first.ruleId(), second.ruleId());
        assertEquals(first.ruleVersion(), second.ruleVersion());
        assertEquals(first.definitionHash(), second.definitionHash());
        assertEquals(2, first.steps().size());

        CepRuleDefinition changedContent = CepRuleDefinition.parse(json.replace("\"2.0\"", "\"2.5\""));
        assertFalse(first.definitionHash().equals(changedContent.definitionHash()));
        CepRuleDefinition scaleOnlyDifference = CepRuleDefinition.parse(json.replace("\"2.0\"", "\"2.00\""));
        assertEquals(first.definitionHash(), scaleOnlyDifference.definitionHash());
        CepRuleDefinition otherInterval = CepRuleDefinition.parse(
                json.replace("\"windowSizeMinutes\"", "\"interval\":\"5m\",\"windowSizeMinutes\""));
        assertFalse(first.definitionHash().equals(otherInterval.definitionHash()));
    }

    @Test
    void parseShouldRejectUnsafeOrSemanticallyInvalidRules() {
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("""
                {"ruleName":"bad","symbol":"BTCUSDT","windowSizeMinutes":1441,
                 "steps":[{"patternName":"a","conditionType":"PRICE_DROP","operator":"LESS_THAN","value":"2"}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("""
                {"ruleName":"bad","symbol":"BTCUSDT","windowSizeMinutes":5,
                 "steps":[{"patternName":"a b","conditionType":"PRICE_ABOVE","operator":"GREATER_THAN","value":"2"}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("""
                {"ruleId":"../../unsafe","ruleVersion":"v1/forged","ruleName":"bad",
                 "symbol":"BTC-USDT","windowSizeMinutes":5,
                 "steps":[{"patternName":"a","conditionType":"PRICE_ABOVE","operator":"GREATER_THAN","value":"2"}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("""
                {"ruleName":"bad","symbol":"NOT_A_PAIR","windowSizeMinutes":5,
                 "steps":[{"patternName":"a","conditionType":"PRICE_ABOVE","operator":"GREATER_THAN","value":"2"}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("""
                {"ruleName":"bad","symbol":"BTC-USDT","windowSizeMinutes":5,
                 "steps":[{"patternName":"a","conditionType":"PRICE_ABOVE","operator":"GREATER_THAN","value":"1e100000"}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("""
                {"ruleName":"bad","symbol":"BTC-USDT","interval":"30s","windowSizeMinutes":5,
                 "steps":[{"patternName":"a","conditionType":"PRICE_ABOVE","operator":"GREATER_THAN","value":"2"}]}
                """));
    }

    @Test
    void conditionShouldMatchDryRunPriceDropAndVolumeSemantics() throws Exception {
        KlineData kline = KlineData.builder()
                .symbol("BTC-USDT")
                .interval("1m")
                .openTime(LocalDateTime.parse("2026-08-20T10:00:00"))
                .closeTime(LocalDateTime.parse("2026-08-20T10:00:59"))
                .open(new BigDecimal("100"))
                .high(new BigDecimal("101"))
                .low(new BigDecimal("96"))
                .close(new BigDecimal("97"))
                .volume(new BigDecimal("30"))
                .trades(10)
                .build();
        CepKlineEvent event = new CepKlineEvent(kline, new BigDecimal("10"));

        CepRuleCondition drop = new CepRuleCondition(new CepRuleDefinition.Step(
                "drop", "PRICE_DROP", "GREATER_THAN", new BigDecimal("2")));
        CepRuleCondition volume = new CepRuleCondition(new CepRuleDefinition.Step(
                "volume", "VOLUME_ANOMALY", "GREATER_THAN_OR_EQUAL", new BigDecimal("3")));

        assertTrue(drop.filter(event, null));
        assertTrue(volume.filter(event, null));
        assertFalse(new CepRuleCondition(new CepRuleDefinition.Step(
                "drop", "PRICE_DROP", "GREATER_THAN", new BigDecimal("3"))).filter(event, null));
    }
}
