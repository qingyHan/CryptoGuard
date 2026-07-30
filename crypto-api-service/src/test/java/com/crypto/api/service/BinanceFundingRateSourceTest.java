package com.crypto.api.service;

import com.crypto.api.config.FundingRateProperties;
import com.crypto.api.dto.FundingRateSnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class BinanceFundingRateSourceTest {

    @Test
    void 应按明确小数口径计算费率年化和基差() {
        FundingRateProperties properties = new FundingRateProperties();
        properties.setSourceBaseUrl("https://funding.test");
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("https://funding.test/fapi/v1/premiumIndex?symbol=BTCUSDT"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"symbol":"BTCUSDT","markPrice":"60100","indexPrice":"60000",
                         "lastFundingRate":"0.0001","nextFundingTime":1717000000000,
                         "time":1716999000000}
                        """, MediaType.APPLICATION_JSON));

        FundingRateSnapshot snapshot = new BinanceFundingRateSource(properties, restTemplate)
                .fetch("btc_usdt");

        assertThat(snapshot.stdSymbol()).isEqualTo("BTC-USDT");
        assertThat(snapshot.exchangeSymbol()).isEqualTo("BTCUSDT");
        assertThat(snapshot.fundingIntervalHours()).isEqualTo(8);
        assertDecimal("0.0001", snapshot.fundingRate());
        assertDecimal("0.1095", snapshot.annualizedRate());
        assertDecimal("100", snapshot.basis());
        assertDecimal("0.001666666667", snapshot.basisRate());
        server.verify();
    }

    @Test
    void 缺少关键价格字段时应失败关闭() {
        FundingRateProperties properties = new FundingRateProperties();
        properties.setSourceBaseUrl("https://funding.test");
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("https://funding.test/fapi/v1/premiumIndex?symbol=BTCUSDT"))
                .andRespond(withSuccess("{\"lastFundingRate\":\"0.0001\"}", MediaType.APPLICATION_JSON));

        BinanceFundingRateSource source = new BinanceFundingRateSource(properties, restTemplate);

        assertThatThrownBy(() -> source.fetch("BTC-USDT"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("markPrice");
    }

    @Test
    void 缺少上游观测时间时不得用本机时间伪造事实时间() {
        FundingRateProperties properties = new FundingRateProperties();
        properties.setSourceBaseUrl("https://funding.test");
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("https://funding.test/fapi/v1/premiumIndex?symbol=BTCUSDT"))
                .andRespond(withSuccess("""
                        {"symbol":"BTCUSDT","markPrice":"60100","indexPrice":"60000",
                         "lastFundingRate":"0.0001"}
                        """, MediaType.APPLICATION_JSON));

        BinanceFundingRateSource source = new BinanceFundingRateSource(properties, restTemplate);

        assertThatThrownBy(() -> source.fetch("BTC-USDT"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("time");
    }

    @Test
    void 年化口径应跟随显式结算间隔而不是硬编码八小时() {
        FundingRateProperties properties = new FundingRateProperties();
        properties.setSourceBaseUrl("https://funding.test");
        properties.setFundingIntervalHours(4);
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("https://funding.test/fapi/v1/premiumIndex?symbol=BTCUSDT"))
                .andRespond(withSuccess("""
                        {"symbol":"BTCUSDT","markPrice":"60100","indexPrice":"60000",
                         "lastFundingRate":"0.0001",
                         "time":1716999000000}
                        """, MediaType.APPLICATION_JSON));

        FundingRateSnapshot snapshot = new BinanceFundingRateSource(properties, restTemplate)
                .fetch("BTC-USDT");

        assertThat(snapshot.fundingIntervalHours()).isEqualTo(4);
        assertDecimal("0.219", snapshot.annualizedRate());
    }

    @Test
    void 上游返回其他交易对时必须失败关闭() {
        FundingRateProperties properties = new FundingRateProperties();
        properties.setSourceBaseUrl("https://funding.test");
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo("https://funding.test/fapi/v1/premiumIndex?symbol=BTCUSDT"))
                .andRespond(withSuccess("""
                        {"symbol":"ETHUSDT","markPrice":"60100","indexPrice":"60000",
                         "lastFundingRate":"0.0001","time":1716999000000}
                        """, MediaType.APPLICATION_JSON));

        BinanceFundingRateSource source = new BinanceFundingRateSource(properties, restTemplate);

        assertThatThrownBy(() -> source.fetch("BTC-USDT"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("交易对");
    }

    private static void assertDecimal(String expected, BigDecimal actual) {
        assertThat(actual.compareTo(new BigDecimal(expected))).isZero();
    }
}
