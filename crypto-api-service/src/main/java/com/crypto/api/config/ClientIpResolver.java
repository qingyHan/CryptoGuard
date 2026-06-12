package com.crypto.api.config;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 客户端真实 IP 解析器（带可信代理边界）。
 *
 * <p><b>[P1-7 / S1 修复] 防 X-Forwarded-For 伪造绕过</b>：
 * 旧实现无条件取 {@code X-Forwarded-For} 第一跳作为客户端 IP，攻击者只要能直连
 * 应用端口（绕过 nginx/网关）即可伪造任意 XFF，绕过基于 IP 的限流/审计。</p>
 *
 * <p>修复策略（业界标准）：</p>
 * <ul>
 *   <li>若 {@code remoteAddr}（TCP 对端）<b>不在</b>可信代理网段 → 这是直连，
 *       <b>完全忽略</b> XFF/X-Real-IP，以 remoteAddr 为准（攻击者无法伪造 TCP 源地址）；</li>
 *   <li>若 {@code remoteAddr} <b>在</b>可信代理网段 → 从 XFF <b>从右向左</b>跳过所有可信代理，
 *       取第一个非可信地址为真实客户端（右侧是我们自己的代理链，左侧才可能被伪造）。</li>
 * </ul>
 *
 * <p>可信代理网段由 {@code crypto.security.trusted-proxies}（CIDR 列表）配置，
 * 默认私网 + 回环（10/8、172.16/12、192.168/16、127/8、::1），覆盖 nginx/k8s 常见前置部署。
 * 生产若代理在公网固定 IP，应显式配置其 CIDR。</p>
 *
 * @author Qingyang Han
 * @since 2.2.0
 */
@Slf4j
@Component
public class ClientIpResolver {

    private static final String DEFAULT_TRUSTED =
            "127.0.0.0/8,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,::1/128,fc00::/7";

    /** IPv4 点分四段（粗匹配，最终交 getByName 校验数值范围）。 */
    private static final Pattern IPV4_LITERAL = Pattern.compile("^[0-9]{1,3}(\\.[0-9]{1,3}){3}$");
    /** IPv6 字面量（含 ':' 的十六进制/冒号/点，覆盖压缩与 v4-mapped 形态）。 */
    private static final Pattern IPV6_LITERAL = Pattern.compile("^[0-9A-Fa-f:.]+:[0-9A-Fa-f:.]*$");

    private final List<CidrRange> trustedProxies = new ArrayList<>();

    /** 以内置默认可信网段（私网+回环）构建，便于测试与无 Spring 上下文场景。 */
    public static ClientIpResolver withDefaultTrustedProxies() {
        return new ClientIpResolver(DEFAULT_TRUSTED);
    }

    public ClientIpResolver(
            @Value("${crypto.security.trusted-proxies:" + DEFAULT_TRUSTED + "}") String trustedCsv) {
        if (trustedCsv != null && !trustedCsv.isBlank()) {
            for (String cidr : trustedCsv.split(",")) {
                String trimmed = cidr.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                try {
                    trustedProxies.add(CidrRange.parse(trimmed));
                } catch (Exception e) {
                    log.warn("Ignoring invalid trusted-proxy CIDR '{}': {}", trimmed, e.getMessage());
                }
            }
        }
        log.info("ClientIpResolver: {} trusted-proxy range(s) configured", trustedProxies.size());
    }

    /**
     * 解析客户端真实 IP；无法解析时回落 remoteAddr。
     */
    public String resolve(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();
        // 直连（对端非可信代理）：忽略一切转发头，TCP 源地址不可伪造
        if (!isTrusted(remoteAddr)) {
            return remoteAddr;
        }
        // 对端是可信代理：从 XFF 右→左跳过可信代理，取首个非可信地址
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            String[] hops = xff.split(",");
            for (int i = hops.length - 1; i >= 0; i--) {
                String hop = hops[i].trim();
                if (!hop.isEmpty() && !isTrusted(hop)) {
                    return hop;
                }
            }
        }
        // 全是可信代理或无 XFF：尝试 X-Real-IP（同样仅在对端可信时才采信）
        String real = request.getHeader("X-Real-IP");
        if (real != null && !real.isBlank()) {
            return real.trim();
        }
        return remoteAddr;
    }

    boolean isTrusted(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        InetAddress addr = parseLiteral(ip.trim());
        if (addr == null) {
            return false;
        }
        for (CidrRange range : trustedProxies) {
            if (range.contains(addr)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 仅解析 IP 字面量（先做形态校验，再交 getByName 数值校验）。
     * 非字面量（主机名、乱码）一律返回 null，<b>绝不触发 DNS</b>——
     * 既防启动期对配置做 DNS，也防对攻击者可控的 XFF 字符串做 DNS。
     */
    private static InetAddress parseLiteral(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        if (!IPV4_LITERAL.matcher(s).matches() && !IPV6_LITERAL.matcher(s).matches()) {
            return null;
        }
        try {
            return InetAddress.getByName(s); // 形态已是字面量，不会 DNS
        } catch (UnknownHostException e) {
            return null;
        }
    }

    // ── CIDR 匹配（IPv4 + IPv6，纯字节前缀比较）────────────────────────────────
    record CidrRange(byte[] network, int prefixBits) {

        static CidrRange parse(String cidr) {
            int slash = cidr.indexOf('/');
            String host = slash >= 0 ? cidr.substring(0, slash) : cidr;
            // 可信代理配置必须是 IP 字面量/CIDR，绝不触发 DNS（启动期 + 安全）
            InetAddress addr = parseLiteral(host);
            if (addr == null) {
                throw new IllegalArgumentException("not an IP literal: " + host);
            }
            byte[] net = addr.getAddress();
            int bits = slash >= 0 ? Integer.parseInt(cidr.substring(slash + 1)) : net.length * 8;
            if (bits < 0 || bits > net.length * 8) {
                throw new IllegalArgumentException("prefix out of range: " + cidr);
            }
            return new CidrRange(net, bits);
        }

        boolean contains(InetAddress addr) {
            byte[] target = addr.getAddress();
            if (target.length != network.length) {
                return false; // 不混用 IPv4/IPv6 比较
            }
            int fullBytes = prefixBits / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (target[i] != network[i]) {
                    return false;
                }
            }
            int remainingBits = prefixBits % 8;
            if (remainingBits > 0) {
                int mask = 0xFF << (8 - remainingBits);
                return (target[fullBytes] & mask) == (network[fullBytes] & mask);
            }
            return true;
        }
    }

    /** 暴露给测试/诊断：当前可信网段数量。 */
    public int trustedRangeCount() {
        return trustedProxies.size();
    }
}
