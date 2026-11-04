package com.crypto.api.security;

/**
 * 一个令牌已被吊销（写入吊销存储之后发布）。WebSocket 层据此立即断开用该令牌建立的会话（N-06）；
 * 其他实例上的会话由周期巡检按吊销存储断开。
 *
 * @param jti 被吊销令牌的 jti
 */
public record TokenRevokedEvent(String jti) {
}
