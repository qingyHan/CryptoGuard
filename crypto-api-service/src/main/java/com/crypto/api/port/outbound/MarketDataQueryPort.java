package com.crypto.api.port.outbound;

import com.crypto.api.dto.MarketDataDTO;

/** Minimal read port required by consumers of current market data. */
public interface MarketDataQueryPort {

    MarketDataDTO.PriceData getRealtimePrice(String symbol, String source);

    MarketDataDTO.KlineResponse getKlineData(MarketDataDTO.KlineQueryRequest request);
}
