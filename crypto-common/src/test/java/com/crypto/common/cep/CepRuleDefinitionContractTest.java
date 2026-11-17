package com.crypto.common.cep;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CepRuleDefinitionContractTest {
    private static final String RULE = """
            {"schemaVersion":2,"ruleName":"累计涨幅","symbol":"btc_usdt","interval":"1m",
             "steps":[{"patternName":"trigger","conditions":[
               {"conditionType":"PRICE_SPIKE","operator":"GREATER_THAN","value":"3.00","observationWindowMinutes":5}
             ]}]}
            """;

    @TestFactory
    List<DynamicTest> sharedPythonJavaContract() throws Exception {
        Path directory = Path.of("").toAbsolutePath();
        while (directory != null && !Files.exists(directory.resolve("tests/fixtures/cep-ir-v2-cases.json"))) {
            directory = directory.getParent();
        }
        assertNotNull(directory, "shared CEP corpus must be available in the checkout");
        JsonNode cases = new ObjectMapper().readTree(directory.resolve("tests/fixtures/cep-ir-v2-cases.json").toFile());
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode item : cases) {
            String json = item.path("rule").toString();
            tests.add(DynamicTest.dynamicTest(item.path("name").asText(), () -> {
                if (item.path("accepted").booleanValue()) {
                    assertDoesNotThrow(() -> CepRuleDefinition.parse(json));
                } else {
                    assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse(json));
                }
            }));
        }
        return tests;
    }

    @Test
    void identityBindsSemanticsButIgnoresEquivalentDecimalScaleAndDisplayName() {
        CepRuleDefinition rule = CepRuleDefinition.parse(RULE);
        assertEquals("BTC-USDT", rule.symbol());
        assertEquals(5, rule.requiredHistoryMinutes());
        assertEquals(rule.definitionHash(), CepRuleDefinition.parse(RULE.replace("3.00", "3.0")).definitionHash());
        assertEquals(rule.definitionHash(), CepRuleDefinition.parse(RULE.replace("累计涨幅", "新名字")).definitionHash());
        assertNotEquals(rule.definitionHash(), CepRuleDefinition.parse(RULE.replace("3.00", "3.01")).definitionHash());
        assertNotEquals(rule.definitionHash(), CepRuleDefinition.parse(RULE.replace("Minutes\":5", "Minutes\":10")).definitionHash());
        assertNotEquals(rule.definitionHash(), CepRuleDefinition.parse(RULE.replace("\"1m\"", "\"5m\"")).definitionHash());
        assertNotEquals(rule.definitionHash(), CepRuleDefinition.parse(RULE.replace("GREATER_THAN\"", "GREATER_THAN_OR_EQUAL\"")).definitionHash());
        assertNotEquals(rule.definitionHash(), CepRuleDefinition.parse(RULE.replace("PRICE_SPIKE", "VOLUME_ANOMALY")).definitionHash());
        assertEquals(10, CepRuleDefinition.parse(RULE.replace("PRICE_SPIKE", "VOLUME_ANOMALY")).requiredHistoryMinutes());
    }

    @Test
    void duplicateKeysTrailingTokensAndCoercibleTextAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse(RULE + " {}"));
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse(RULE.replace("\"schemaVersion\":2", "\"schemaVersion\":1,\"schemaVersion\":2")));
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse(RULE.replace("\"ruleName\":\"累计涨幅\"", "\"ruleName\":12")));
        assertThrows(IllegalArgumentException.class, () -> CepRuleDefinition.parse("[]"));
    }
}
