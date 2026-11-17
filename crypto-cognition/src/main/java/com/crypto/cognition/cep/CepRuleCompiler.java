package com.crypto.cognition.cep;

import com.crypto.common.cep.CepRuleDefinition;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.stereotype.Service;

import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.Capability.CEP_COMPILE;
import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.ExecutionPath.*;
import static com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder.Reason.*;

/** Python 独占自然语言编译；Java 只校验公共 IR 并记录真实调用结果。 */
@Service
public class CepRuleCompiler {
    private final CognitionSidecarGateway sidecarGateway;
    private final CognitionSidecarOutcomeRecorder outcomeRecorder;

    public CepRuleCompiler(CognitionSidecarGateway sidecarGateway, CognitionSidecarOutcomeRecorder outcomeRecorder) {
        this.sidecarGateway = sidecarGateway;
        this.outcomeRecorder = outcomeRecorder;
    }

    public String compile(String naturalLanguage, String defaultSymbol) {
        if (naturalLanguage == null || naturalLanguage.isBlank() || naturalLanguage.length() > 4000) {
            outcomeRecorder.record(CEP_COMPILE, FAILED, PRECONDITION_FAILED);
            throw new IllegalArgumentException("规则描述必须包含 1 到 4000 个字符");
        }
        if (!sidecarGateway.isEnabled()) {
            outcomeRecorder.record(CEP_COMPILE, FAILED, DISABLED);
            throw new CepCompilationException(CepCompilationException.Failure.UNAVAILABLE);
        }
        CepCompileResponseDto response;
        try {
            response = sidecarGateway.post("/api/cognition/cep/compile",
                    new CepCompileRequestDto(naturalLanguage, defaultSymbol), CepCompileResponseDto.class);
        } catch (CognitionSidecarGateway.SidecarCallException exception) {
            boolean rejected = exception.getStatusCode() == 400 || exception.getStatusCode() == 422;
            outcomeRecorder.record(CEP_COMPILE, FAILED, rejected ? PRECONDITION_FAILED : CALL_FAILED);
            throw new CepCompilationException(rejected ? CepCompilationException.Failure.INPUT_REJECTED
                    : CepCompilationException.Failure.UNAVAILABLE, exception);
        } catch (RuntimeException exception) {
            outcomeRecorder.record(CEP_COMPILE, FAILED, CALL_FAILED);
            throw new CepCompilationException(CepCompilationException.Failure.UNAVAILABLE, exception);
        }
        String json = response == null ? null : response.getCompiledRuleJson();
        try {
            CepRuleDefinition.parse(json);
        } catch (IllegalArgumentException exception) {
            outcomeRecorder.record(CEP_COMPILE, FAILED, INVALID_RESPONSE);
            throw new CepCompilationException(CepCompilationException.Failure.INVALID_RESPONSE, exception);
        }
        outcomeRecorder.record(CEP_COMPILE, SIDECAR, NONE);
        return json;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CepCompileRequestDto {
        private String naturalLanguage;
        private String defaultSymbol;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CepCompileResponseDto {
        private String compiledRuleJson;
    }
}
