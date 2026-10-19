/**
 * Every realtime destination the application subscribes to, and the backend's subscription rule.
 * The backend tears down the whole connection when a SUBSCRIBE is refused (WebSocketConfig
 * `isDestinationAllowed`), so destinations are only ever built here, and `isAllowed` mirrors that rule;
 * `verify:contracts` checks these lists against the backend's push and ACL code.
 *
 * Self-contained (no imports): the contract check runs it directly under Node.
 */

/** Whose events a scoped topic carries; the ids come from the signed-in profile, which matches the JWT. */
export interface TopicScope {
  tenantId: number | null
  userId: number
}

/** The topics the application uses, as public destinations; scoped variants add a tenant or user prefix. */
export const TOPIC_BASES = [
  '/topic/alerts',
  '/topic/alert-brief',
  '/topic/price',
  '/topic/arbitrage',
  '/topic/dq-quarantine',
  '/topic/system',
] as const

/** The suffixes the backend allows under the tenant and tenant-user prefixes. */
export const SCOPED_SUFFIXES = ['alerts', 'alert-brief', 'arbitrage'] as const
type ScopedSuffix = (typeof SCOPED_SUFFIXES)[number]

function scoped(suffix: ScopedSuffix, scope: TopicScope | undefined, perUser: boolean): string {
  if (scope === undefined || scope.tenantId === null) return `/topic/${suffix}`
  return perUser
    ? `/topic/tenant/${String(scope.tenantId)}/user/${String(scope.userId)}/${suffix}`
    : `/topic/tenant/${String(scope.tenantId)}/${suffix}`
}

export const topics = {
  /** Alerts for everyone, for the user's tenant, or (perUser) for the user alone. */
  alerts: (scope?: TopicScope, perUser = false): string => scoped('alerts', scope, perUser),
  alertBrief: (scope?: TopicScope, perUser = false): string => scoped('alert-brief', scope, perUser),
  /** The fused price of one symbol (`BTC-USDT`), at most ten pushes a second. */
  price: (symbol: string): string => `/topic/price/${symbol}`,
  arbitrage: (scope?: TopicScope): string => scoped('arbitrage', scope, false),
  dqQuarantine: (): string => '/topic/dq-quarantine',
  dqQuarantineOf: (symbol: string): string => `/topic/dq-quarantine/${symbol}`,
  dqIncident: (): string => '/topic/dq-quarantine/incident',
  system: (): string => '/topic/system',
  notifications: (): string => '/user/queue/notifications',
} as const

export interface TopicPrincipal {
  tenantId: number | null
  userId: number
  roles: readonly string[]
}

/** The public topics the backend allows anyone signed in to subscribe to, with their sub-paths. */
export const PUBLIC_TOPICS = [
  '/topic/alerts',
  '/topic/alert-brief',
  '/topic/price',
  '/topic/market',
  '/topic/arbitrage',
  '/topic/dq',
  '/topic/dq-quarantine',
  '/topic/notification',
  '/topic/heartbeat',
  '/topic/system',
] as const

const matches = (destination: string, topic: string): boolean =>
  destination === topic || destination.startsWith(`${topic}/`)

/** Whether the backend lets `principal` subscribe to `destination` (WebSocketConfig.isDestinationAllowed). */
export function isAllowed(destination: string, principal: TopicPrincipal): boolean {
  if (destination.startsWith('/topic/tenant/')) {
    const segments = destination.split('/')
    if (principal.tenantId === null || segments.length < 5 || segments[3] !== String(principal.tenantId)) return false
    let suffixStart = 4
    if (segments[4] === 'user') {
      if (segments.length < 7 || segments[5] !== String(principal.userId)) return false
      suffixStart = 6
    }
    const suffix = `/topic/${segments.slice(suffixStart).join('/')}`
    return SCOPED_SUFFIXES.some((allowed) => matches(suffix, `/topic/${allowed}`))
  }
  if (destination.startsWith('/topic/admin/')) return principal.roles.includes('ROLE_ADMIN')
  if (destination.startsWith('/user/')) return destination === '/user/queue/notifications'
  if (destination.startsWith('/topic/')) {
    return PUBLIC_TOPICS.some((topic) => matches(destination, topic)) || destination.startsWith('/topic/public/')
  }
  return false
}
