/**
 * Checks the frontend's realtime topic table against the backend's own code:
 * - every topic the application subscribes to is one the backend actually pushes
 *   (string literals of WebSocketPushService), and
 * - the frontend's copy of the subscription rule lists exactly the topics and scoped suffixes the
 *   backend allows (WebSocketConfig `topicMatches(..., "/topic/…")`), so a backend change that would
 *   make a subscription tear down the connection fails the gate instead of reaching users.
 */

export interface TopicTable {
  /** Public destinations the application subscribes to (scoped ones are built from them). */
  topicBases: readonly string[]
  /** The frontend's copy of the backend's public allow-list. */
  publicTopics: readonly string[]
  /** The frontend's copy of the suffixes the backend allows under tenant and user prefixes. */
  scopedSuffixes: readonly string[]
}

const literals = (source: string): string[] =>
  [...source.matchAll(/"((?:[^"\\]|\\.)*)"/g)].map((match) => match[1] ?? '')

/** The topics the backend's subscription rule allows, as `{ public, scoped }`. */
export function readBackendAcl(configSource: string): { public: string[]; scoped: string[] } {
  const scoped = [
    ...configSource.matchAll(/topicMatches\(\s*"\/topic\/"\s*\+\s*suffix\s*,\s*"\/topic\/([^"]+)"\s*\)/g),
  ].map((match) => match[1] ?? '')
  const publicTopics = [...configSource.matchAll(/topicMatches\(\s*dest\s*,\s*"(\/topic\/[^"]+)"\s*\)/g)].map(
    (match) => match[1] ?? '',
  )
  return { public: publicTopics, scoped }
}

/** Whether the push service sends to `base` (or a sub-path), directly or through a scoped suffix. */
function isPushed(base: string, pushLiterals: readonly string[]): boolean {
  const suffix = base.replace(/^\/topic\//, '')
  return pushLiterals.some(
    (literal) => literal === base || literal === `${base}/` || literal.startsWith(`${base}/`) || literal === suffix,
  )
}

const sorted = (values: readonly string[]): string[] => [...new Set(values)].toSorted()

export function reconcileTopics(table: TopicTable, pushSource: string, configSource: string): string[] {
  const problems: string[] = []
  const pushLiterals = literals(pushSource)
  const acl = readBackendAcl(configSource)
  if (acl.public.length === 0) problems.push('WebSocketConfig: no topicMatches(dest, "/topic/…") rule could be read')

  for (const base of table.topicBases) {
    if (!isPushed(base, pushLiterals)) problems.push(`${base}: the backend's WebSocketPushService never sends to it`)
    if (!acl.public.includes(base)) problems.push(`${base}: the backend's subscription rule does not allow it`)
  }
  const frontendPublic = sorted(table.publicTopics)
  const backendPublic = sorted(acl.public)
  if (JSON.stringify(frontendPublic) !== JSON.stringify(backendPublic)) {
    problems.push(
      `public topics differ: frontend allows ${frontendPublic.join(', ')}; backend allows ${backendPublic.join(', ')}`,
    )
  }
  const frontendScoped = sorted(table.scopedSuffixes)
  const backendScoped = sorted(acl.scoped)
  if (JSON.stringify(frontendScoped) !== JSON.stringify(backendScoped)) {
    problems.push(
      `scoped suffixes differ: frontend allows ${frontendScoped.join(', ')}; backend allows ${backendScoped.join(', ')}`,
    )
  }
  if (!pushLiterals.includes('/queue/notifications')) {
    problems.push('/user/queue/notifications: the backend no longer sends user notifications to /queue/notifications')
  }
  if (!configSource.includes('"/user/queue/notifications"')) {
    problems.push('/user/queue/notifications: the backend no longer allows subscribing to it')
  }
  return problems
}
