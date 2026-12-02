package com.crypto.api.cognition.sidecar;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.SymbolMappingView;
import com.crypto.api.service.SymbolMappingQueryService;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Collector 使用内部令牌读取完整的启用符号映射。 */
@RestController
@RequestMapping("/api/internal/symbol-mappings")
public class InternalSymbolMappingController {
    private final SymbolMappingQueryService queryService;

    public InternalSymbolMappingController(SymbolMappingQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping
    public ApiResponse<List<SymbolMappingView>> listEnabledMappings() {
        CognitionRequestBudget.requireCurrentTime();
        return ApiResponse.success(queryService.listEnabledMappings());
    }
}
