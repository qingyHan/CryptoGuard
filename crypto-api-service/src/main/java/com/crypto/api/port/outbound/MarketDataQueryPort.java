package com.crypto.api.port.outbound;

import com.crypto.api.dto.MarketDataDTO;

/** 交易行情读取边界，当前报价不依赖历史统计或展示用参考价。 */
public interface MarketDataQueryPort {

    /**
     * 无合格报价时返回空，不读取历史兜底或展示用涨跌幅基准。
     * @throws QuoteStoreUnavailableException 报价存储读取失败或仍在退避期
     */
    MarketDataDTO.PriceData getCurrentQuote(String symbol, String source);

    /** 单次条数不超过 {@link MarketDataDTO.KlineQueryRequest#MAX_LIMIT}，超额按该上限截断。 */
    MarketDataDTO.KlineResponse getKlineData(MarketDataDTO.KlineQueryRequest request);

    final class QuoteStoreUnavailableException extends RuntimeException {
        public QuoteStoreUnavailableException(Throwable cause) {
            super("Current quote store is unavailable", cause);
        }
    }
}
