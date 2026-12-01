package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientIpResolverTest {

    private final ClientIpResolver resolver = ClientIpResolver.withDefaultTrustedProxies();

    private MockHttpServletRequest req(String remoteAddr, String xff, String realIp) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr(remoteAddr);
        if (xff != null) r.addHeader("X-Forwarded-For", xff);
        if (realIp != null) r.addHeader("X-Real-IP", realIp);
        return r;
    }

    @Test
    void directConnection_ignoresForwardedHeaders() {
        // 对端是公网 IP（非可信代理）→ 完全忽略 XFF/X-Real-IP，以 remoteAddr 为准
        assertEquals("203.0.113.10",
                resolver.resolve(req("203.0.113.10", "10.0.0.1", "192.168.1.1")));
    }

    @Test
    void behindTrustedProxy_takesRealClientFromXff() {
        // 对端是可信代理 10.0.0.1 → XFF 右→左跳过可信代理，取首个非可信地址
        assertEquals("203.0.113.50",
                resolver.resolve(req("10.0.0.1", "203.0.113.50, 10.0.0.1", null)));
    }

    @Test
    void behindTrustedProxy_multipleProxyHopsSkipped() {
        // 客户端 → 公网, 经两层内网代理：取最左的真实客户端
        assertEquals("198.51.100.7",
                resolver.resolve(req("172.16.0.5", "198.51.100.7, 10.0.0.1, 172.16.0.5", null)));
    }

    @Test
    void behindTrustedProxy_allHopsTrusted_fallsBackToXRealIp() {
        // XFF 全是可信内网地址 → 回落 X-Real-IP
        assertEquals("198.51.100.9",
                resolver.resolve(req("10.0.0.1", "10.0.0.2, 10.0.0.1", "198.51.100.9")));
    }

    @Test
    void behindTrustedProxy_noHeaders_fallsBackToRemoteAddr() {
        assertEquals("10.0.0.1", resolver.resolve(req("10.0.0.1", null, null)));
    }

    @Test
    void trustedRangeMatching_ipv4AndLoopback() {
        assertTrue(resolver.isTrusted("127.0.0.1"));
        assertTrue(resolver.isTrusted("10.255.255.255"));
        assertTrue(resolver.isTrusted("172.16.0.1"));
        assertTrue(resolver.isTrusted("172.31.255.255"));
        assertTrue(resolver.isTrusted("192.168.100.1"));
        assertFalse(resolver.isTrusted("172.32.0.1"));   // 172.16/12 边界外
        assertFalse(resolver.isTrusted("8.8.8.8"));
        assertFalse(resolver.isTrusted("203.0.113.1"));
    }

    @Test
    void emptyTrustedList_treatsEverythingAsDirect() {
        ClientIpResolver none = new ClientIpResolver("");
        assertFalse(none.isTrusted("10.0.0.1"));
        // 无可信代理 → 即便对端是内网也按直连，忽略 XFF
        assertEquals("10.0.0.1", none.resolve(req("10.0.0.1", "203.0.113.50", null)));
    }

    @Test
    void invalidCidrIgnored_validOnesStillLoad() {
        ClientIpResolver r = new ClientIpResolver("not-a-cidr, 10.0.0.0/8, 999.999/8");
        assertTrue(r.isTrusted("10.1.2.3"));
        assertFalse(r.isTrusted("203.0.113.1"));
        assertEquals("203.0.113.50", r.resolve(req("10.1.2.3", "203.0.113.50", null)));
    }
}
