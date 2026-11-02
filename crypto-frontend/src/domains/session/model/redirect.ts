/** Where a successful sign-in lands when no safe destination was given. */
export const DEFAULT_DESTINATION = '/dashboard'

/**
 * The page to open after signing in. Only a path on this site is accepted: it must start with a single
 * `/` and contain no backslash, whitespace or control character — browsers drop tabs and newlines and
 * read `\` as `/`, so `/\evil.example` or `/<tab>/evil.example` would lead to another host. It must not
 * be the sign-in page itself, in any letter case or with a trailing slash. Anything else falls back to
 * the default destination.
 */
export function safeRedirect(raw: unknown): string {
  if (typeof raw !== 'string' || !raw.startsWith('/') || raw.startsWith('//')) return DEFAULT_DESTINATION
  if (/[\s\\\p{Cc}]/u.test(raw)) return DEFAULT_DESTINATION
  const path = (raw.split(/[?#]/)[0] ?? '').replace(/\/+$/, '').toLowerCase()
  if (path === '/login') return DEFAULT_DESTINATION
  return raw
}

/** Why the sign-in page was opened, when the application sent the user there. */
export type LoginReason = 'session-changed' | 'signed-out' | 'expired' | 'unavailable'

const MESSAGES: Readonly<Record<LoginReason, string>> = {
  'session-changed': '其他标签页的登录状态已变更，本页已清空旧会话，请重新登录。',
  'signed-out': '你已退出登录。',
  expired: '登录已过期，请重新登录。',
  // The service could not be reached to renew the sign-in: not the same as being signed out.
  unavailable: '暂时连不上服务，无法确认登录状态。服务恢复后刷新页面即可继续，也可以重新登录。',
}

export const isLoginReason = (value: unknown): value is LoginReason =>
  value === 'session-changed' || value === 'signed-out' || value === 'expired' || value === 'unavailable'

/** The notice shown above the sign-in form for a reason, or undefined for none. */
export function loginReasonMessage(reason: unknown): string | undefined {
  return isLoginReason(reason) ? MESSAGES[reason] : undefined
}
