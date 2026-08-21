export const DEFAULT_REFRESH_FAILURE_COOLDOWN_MS = 30_000

/**
 * 创建续签失败冷却器。它不替代并发单飞，只负责抑制连续网络失败造成的周期性请求风暴。
 */
export const createRefreshBackoff = ({
  cooldownMs = DEFAULT_REFRESH_FAILURE_COOLDOWN_MS,
  now = Date.now
} = {}) => {
  const safeCooldownMs = Math.max(1_000, Number(cooldownMs) || DEFAULT_REFRESH_FAILURE_COOLDOWN_MS)
  let blockedUntil = 0

  return {
    canAttempt() {
      return now() >= blockedUntil
    },
    recordFailure() {
      blockedUntil = now() + safeCooldownMs
    },
    recordSuccess() {
      blockedUntil = 0
    },
    remainingMs() {
      return Math.max(0, blockedUntil - now())
    }
  }
}
