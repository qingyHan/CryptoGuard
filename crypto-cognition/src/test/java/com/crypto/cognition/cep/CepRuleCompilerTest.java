package com.crypto.cognition.cep;

import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.crypto.common.cep.CepRuleDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.Capability.CEP_COMPILE;
import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.ExecutionPath.*;
import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.Reason.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CepRuleCompilerTest {
    private static final String RULE = """
            {"schemaVersion":2,"ruleName":"累计涨幅","symbol":"BTC-USDT","interval":"1m",
             "steps":[{"patternName":"trigger","conditions":[{"conditionType":"PRICE_SPIKE",
               "operator":"GREATER_THAN","value":"1","observationWindowMinutes":5}]}]}
            """;
    private CognitionSidecarGateway gateway;
    private CognitionSidecarOutcomeRecorder recorder;
    private CepRuleCompiler compiler;

    @BeforeEach
    void setUp() {
        gateway = mock(CognitionSidecarGateway.class);
        recorder = mock(CognitionSidecarOutcomeRecorder.class);
        compiler = new CepRuleCompiler(gateway, recorder);
    }

    @Test
    void delegatesUnchangedLanguageAndOptionalDefaultThenValidatesSharedContract() {
        when(gateway.isEnabled()).thenReturn(true);
        when(gateway.post(anyString(), any(), eq(CepRuleCompiler.CepCompileResponseDto.class)))
                .thenReturn(new CepRuleCompiler.CepCompileResponseDto(RULE));
        assertEquals(RULE, compiler.compile("BTC过去五分钟上涨超过1%", null));
        var request = ArgumentCaptor.forClass(CepRuleCompiler.CepCompileRequestDto.class);
        verify(gateway).post(eq("/api/cognition/cep/compile"), request.capture(), eq(CepRuleCompiler.CepCompileResponseDto.class));
        assertEquals("BTC过去五分钟上涨超过1%", request.getValue().getNaturalLanguage());
        assertNull(request.getValue().getDefaultSymbol());
        assertEquals(5, CepRuleDefinition.parse(RULE).requiredHistoryMinutes());
        verify(recorder).record(CEP_COMPILE, SIDECAR, NONE);
        verifyNoMoreInteractions(recorder);
    }

    @Test
    void disabledCompilerIsUnavailableAndDoesNotInventJavaRule() {
        var exception = assertThrows(CepCompilationException.class, () -> compiler.compile("BTC 5分钟涨1%", "BTCUSDT"));
        assertEquals(CepCompilationException.Failure.UNAVAILABLE, exception.failure());
        verify(recorder).record(CEP_COMPILE, FAILED, DISABLED);
        verify(gateway, never()).post(anyString(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 400, 422, 429, 500, 503})
    void statusFailuresAreClassifiedWithoutReturningFallbackOrUpstreamDetails(int status) {
        when(gateway.isEnabled()).thenReturn(true);
        when(gateway.post(anyString(), any(), eq(CepRuleCompiler.CepCompileResponseDto.class)))
                .thenThrow(new CognitionSidecarGateway.SidecarCallException("/private", status, "synthetic-private-response", null));
        var exception = assertThrows(CepCompilationException.class, () -> compiler.compile("规则", "BTC-USDT"));
        boolean input = status == 400 || status == 422;
        assertEquals(input ? CepCompilationException.Failure.INPUT_REJECTED : CepCompilationException.Failure.UNAVAILABLE, exception.failure());
        assertFalse(exception.getMessage().contains("synthetic-private-response"));
        verify(recorder).record(CEP_COMPILE, FAILED, input ? PRECONDITION_FAILED : CALL_FAILED);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "{}", "not-json", "{\"schemaVersion\":1}"})
    void invalidUpstreamRulesAreServiceFailuresRatherThanUserErrors(String json) {
        when(gateway.isEnabled()).thenReturn(true);
        when(gateway.post(anyString(), any(), eq(CepRuleCompiler.CepCompileResponseDto.class)))
                .thenReturn(new CepRuleCompiler.CepCompileResponseDto(json));
        var exception = assertThrows(CepCompilationException.class, () -> compiler.compile("规则", "BTC-USDT"));
        assertEquals(CepCompilationException.Failure.INVALID_RESPONSE, exception.failure());
        verify(recorder).record(CEP_COMPILE, FAILED, INVALID_RESPONSE);
    }

    @Test
    void invalidNaturalLanguageIsRejectedWithoutAnySidecarInteraction() {
        assertThrows(IllegalArgumentException.class, () -> compiler.compile(" ", null));
        assertThrows(IllegalArgumentException.class, () -> compiler.compile("x".repeat(4001), null));
        verifyNoInteractions(gateway);
        verify(recorder, times(2)).record(CEP_COMPILE, FAILED, PRECONDITION_FAILED);
    }
}
