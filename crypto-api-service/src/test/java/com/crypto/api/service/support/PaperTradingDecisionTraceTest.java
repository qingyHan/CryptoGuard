package com.crypto.api.service.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * [P5-A4] decision trace id 的跨端契约测试。
 * <p>
 * 后端自动喂数产生的 KPI 事件必须与前端 {@code buildPaperTradingDecisionTraceId}
 * （PaperTradingWorkspace.vue）生成**逐字符相同**的 trace id，否则同一账户的建议事件会在
 * {@code ads_decision_trace_event} 中裂成两条 trace，闭合率被稀释。
 * 前端规则：各段 trim 后把 {@code [^A-Za-z0-9_.-]} 替换为 {@code _}；空值/空串段为
 * {@code UNSPECIFIED}；替换后为空串也回落 {@code UNSPECIFIED}；以 {@code :} 连接，前缀 {@code paper}。
 * </p>
 */
@DisplayName("PaperTradingDecisionTrace — 与前端 trace id 格式的跨端契约")
class PaperTradingDecisionTraceTest {

    @Test
    @DisplayName("golden：常规输入与前端输出逐字符一致")
    void shouldMatchFrontendGoldenVector() {
        String traceId = PaperTradingDecisionTrace.buildTraceId(
                "acc123", "BTC-USDT", "1m", 1700000000000L, "SYSTEM", "BUY");

        assertThat(traceId).isEqualTo("paper:acc123:BTC-USDT:1m:1700000000000:SYSTEM:BUY");
    }

    @Test
    @DisplayName("空 signal 段回落 UNSPECIFIED（前端 || 'UNSPECIFIED' 语义）")
    void shouldFallBackToUnspecifiedForMissingSignal() {
        String traceId = PaperTradingDecisionTrace.buildTraceId(
                "acc123", "BTC-USDT", "1m", 1700000000000L, "SYSTEM", null);

        assertThat(traceId).isEqualTo("paper:acc123:BTC-USDT:1m:1700000000000:SYSTEM:UNSPECIFIED");
    }

    @Test
    @DisplayName("非法字符替换为下划线，且先 trim 再替换")
    void shouldNormalizeIllegalCharacters() {
        String traceId = PaperTradingDecisionTrace.buildTraceId(
                " acc/1 ", "BTC/USDT", "1m", 1700000000000L, "SY STEM", "BUY");

        assertThat(traceId).isEqualTo("paper:acc_1:BTC_USDT:1m:1700000000000:SY_STEM:BUY");
    }

    @Test
    @DisplayName("null accountId/时间戳段回落 UNSPECIFIED")
    void shouldFallBackForNullParts() {
        String traceId = PaperTradingDecisionTrace.buildTraceId(
                null, "BTC-USDT", "1m", null, "SYSTEM", "HOLD");

        assertThat(traceId).isEqualTo("paper:UNSPECIFIED:BTC-USDT:1m:UNSPECIFIED:SYSTEM:HOLD");
    }
}
