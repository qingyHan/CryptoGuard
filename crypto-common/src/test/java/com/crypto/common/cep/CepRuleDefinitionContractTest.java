package com.crypto.common.cep;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CepRuleDefinitionContractTest {

    @Test
    void parseNormalizesIdentityAndBindsCanonicalDigest() {
        CepRuleDefinition definition = CepRuleDefinition.parse("""
                {
                  "ruleName": "短时上涨",
                  "symbol": "btc_usdt",
                  "windowSizeMinutes": 5,
                  "steps": [
                    {"patternName": "spike", "conditionType": "price_spike", "operator": "greater_than", "value": "3.00"}
                  ]
                }
                """);

        assertEquals("BTC-USDT", definition.symbol());
        assertEquals("1m", definition.interval());
        assertEquals(1, definition.steps().size());
        assertEquals(new BigDecimal("3"), definition.steps().getFirst().value());
        assertEquals(16, definition.definitionHash().length());
    }

    @Test
    void parseRejectsMissingRootAndInvalidStepContract() {
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("[]"));
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("""
                {"ruleName":"bad","symbol":"BTC-USDT","windowSizeMinutes":5,"steps":[]}
                """));
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("""
                {"ruleName":"bad","symbol":"BTC-USDT","windowSizeMinutes":5,"steps":[
                  {"patternName":"same","conditionType":"PRICE_SPIKE","operator":"GREATER_THAN","value":"1"},
                  {"patternName":"same","conditionType":"PRICE_DROP","operator":"GREATER_THAN","value":"1"}
                ]}
                """));
    }

    @Test
    void parseRejectsUnsupportedOperatorAndNegativeThreshold() {
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("""
                {"ruleName":"bad","symbol":"BTC-USDT","windowSizeMinutes":5,"steps":[
                  {"patternName":"spike","conditionType":"PRICE_SPIKE","operator":"LESS_THAN","value":"1"}
                ]}
                """));
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("""
                {"ruleName":"bad","symbol":"BTC-USDT","windowSizeMinutes":5,"steps":[
                  {"patternName":"spike","conditionType":"PRICE_SPIKE","operator":"GREATER_THAN","value":"-1"}
                ]}
                """));
    }
}
