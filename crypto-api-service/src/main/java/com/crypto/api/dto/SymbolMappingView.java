package com.crypto.api.dto;

import com.crypto.api.entity.InstrumentDim;
import lombok.Builder;
import lombok.Value;

/**
 * 公开交易对映射视图
 */
@Value
@Builder
public class SymbolMappingView {
    String exchange;
    String sourceSymbol;
    String stdSymbol;
    String baseCurrency;
    String quoteCurrency;
    boolean enabled;

    public static SymbolMappingView from(InstrumentDim instrumentDim) {
        return SymbolMappingView.builder()
                .exchange(instrumentDim.getExchange())
                .sourceSymbol(instrumentDim.getSourceSymbol())
                .stdSymbol(instrumentDim.getStdSymbol())
                .baseCurrency(instrumentDim.getBaseCurrency())
                .quoteCurrency(instrumentDim.getQuoteCurrency())
                .enabled(instrumentDim.getStatus() != null && instrumentDim.getStatus() == 1)
                .build();
    }
}
