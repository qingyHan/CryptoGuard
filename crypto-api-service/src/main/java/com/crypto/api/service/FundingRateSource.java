package com.crypto.api.service;

import com.crypto.api.dto.FundingRateSnapshot;

/** 外部永续资金费率数据源端口。 */
public interface FundingRateSource {

    FundingRateSnapshot fetch(String stdSymbol);
}
