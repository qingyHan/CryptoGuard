package com.crypto.api.cognition.sidecar;

import com.crypto.api.dto.FundingRateHistoryResponse;
import com.crypto.api.service.FundingRateHistoryService;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Python Agent 读取 Java/ClickHouse 资金费率事实的内部只读端点。 */
@RestController
@RequestMapping("/api/internal/funding-rate")
public class InternalFundingRateController {

    private final FundingRateHistoryService historyService;

    public InternalFundingRateController(FundingRateHistoryService historyService) {
        this.historyService = historyService;
    }

    @GetMapping
    public FundingRateHistoryResponse history(
            @RequestParam String symbol,
            @RequestParam(defaultValue = "168") int hours,
            @RequestParam(defaultValue = "168") int limit) {
        CognitionRequestBudget.requireCurrentTime();
        return historyService.history(symbol, hours, limit);
    }
}
