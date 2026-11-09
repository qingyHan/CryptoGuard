package com.crypto.api.security;

/**
 * 某用户在 {@code cutoffEpochSecond}（含）及之前签发的令牌已全部失效（FR-26，登出所有设备）；
 * 本实例据此断开该用户在此之前建立的 WebSocket 会话。
 */
public record UserTokensRevokedEvent(Long userId, long cutoffEpochSecond) {
}
