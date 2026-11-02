/**
 * Whitelist readers for the two administrative reads. Both bodies are bare (no ApiResponse envelope).
 * Any deviation from the contract throws, so the panels say "cannot tell" rather than showing a
 * half-understood configuration as "not configured" or a console as healthy.
 */
import type { AiConfiguration, ProviderReadiness } from '../model/ai-configuration'
import type { ConsoleEntry, ConsoleLink, ConsoleStatus } from '../model/system-consoles'

function fail(what: string): never {
  throw new TypeError(`Unexpected ${what} in an administrative response.`)
}

const isRecord = (value: unknown): value is Record<string, unknown> => typeof value === 'object' && value !== null

function bool(record: Record<string, unknown>, key: string): boolean {
  const value = record[key]
  return typeof value === 'boolean' ? value : fail(key)
}

function integer(record: Record<string, unknown>, key: string, min: number, max: number): number {
  const value = record[key]
  return typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max ? value : fail(key)
}

function provider(value: unknown, slot: ProviderReadiness['slot']): ProviderReadiness {
  if (!isRecord(value) || value['slot'] !== slot) return fail(`provider ${slot}`)
  const readiness = {
    slot,
    hasEndpoint: bool(value, 'hasEndpoint'),
    hasModel: bool(value, 'hasModel'),
    hasKey: bool(value, 'hasKey'),
    configured: bool(value, 'configured'),
  }
  const complete = readiness.hasEndpoint && readiness.hasModel && readiness.hasKey
  return complete === readiness.configured ? readiness : fail(`configured flag of ${slot}`)
}

/** GET /admin/settings/ai. Only the listed fields are kept; anything else (secrets included) is dropped. */
export function aiConfigurationOf(data: unknown): AiConfiguration {
  if (!isRecord(data)) return fail('configuration body')
  if (data['configurationSource'] !== 'PROCESS_SETTINGS') fail('configurationSource')
  if (data['connectivity'] !== 'NOT_TESTED') fail('connectivity')
  if (data['evidenceValidation'] !== 'NOT_TESTED') fail('evidenceValidation')
  const providers = data['providers']
  if (!Array.isArray(providers) || providers.length !== 2) return fail('providers')
  const pair = [provider(providers[0], 'primary'), provider(providers[1], 'secondary')] as const
  const configuration: AiConfiguration = {
    forcedOff: bool(data, 'forcedOff'),
    canAttemptLlm: bool(data, 'canAttemptLlm'),
    timeoutSeconds: integer(data, 'timeoutSeconds', 1, 300),
    maxRetries: integer(data, 'maxRetries', 0, 10),
    providers: pair,
  }
  const usable = !configuration.forcedOff && pair.some((slot) => slot.configured)
  return configuration.canAttemptLlm === usable ? configuration : fail('canAttemptLlm')
}

const STATUSES: ReadonlySet<string> = new Set<ConsoleStatus>([
  'RUNNING',
  'STARTING',
  'FAILED',
  'STOPPED',
  'DEGRADED',
  'DISCONNECTED',
  'ERROR',
  'UNKNOWN',
])
const isStatus = (value: unknown): value is ConsoleStatus => typeof value === 'string' && STATUSES.has(value)
const ORDER = ['flink', 'grafana', 'prometheus'] as const

function parseUrl(text: string): URL | undefined {
  try {
    return new URL(text)
  } catch {
    return undefined
  }
}

function linkOf(record: Record<string, unknown>): ConsoleLink {
  const url = record['consoleUrl']
  const absent = url === null || url === undefined
  switch (record['linkState']) {
    case 'CONFIGURED': {
      if (typeof url !== 'string') return fail('consoleUrl')
      const parsed = parseUrl(url)
      const safe =
        parsed !== undefined &&
        (parsed.protocol === 'http:' || parsed.protocol === 'https:') &&
        parsed.username === '' &&
        parsed.password === '' &&
        parsed.search === '' &&
        parsed.hash === ''
      return safe ? { state: 'configured', url } : fail('consoleUrl')
    }
    case 'NOT_CONFIGURED':
      return absent ? { state: 'not-configured' } : fail('consoleUrl')
    case 'INVALID_CONFIGURATION':
      return absent ? { state: 'invalid' } : fail('consoleUrl')
    default:
      return fail('linkState')
  }
}

function consoleOf(value: unknown, id: (typeof ORDER)[number]): ConsoleEntry {
  if (!isRecord(value) || value['id'] !== id) return fail(`console ${id}`)
  const name = value['name']
  if (typeof name !== 'string' || name.trim() === '') return fail('name')
  const roles = value['accessRoles']
  if (!Array.isArray(roles) || roles.length !== 2 || roles[0] !== 'ROLE_ADMIN' || roles[1] !== 'ROLE_OPS') {
    return fail('accessRoles')
  }
  const status = value['status']
  if (!isStatus(status)) return fail('status')
  const checkedAt = value['checkedAt']
  if (id === 'flink') {
    if (value['checkScope'] !== 'REQUIRED_FLINK_JOBS') fail('checkScope')
    // Any positive time is accepted: rejecting one from a clock a little ahead would lose the whole directory.
    if (typeof checkedAt !== 'number' || !Number.isSafeInteger(checkedAt) || checkedAt <= 0) fail('checkedAt')
    return { id, name, status, probed: true, checkedAt, link: linkOf(value) }
  }
  // Consoles without a probe carry no health and no check time; a made-up one is rejected.
  const unprobed =
    status === 'UNKNOWN' &&
    value['checkScope'] === 'NOT_CHECKED' &&
    (checkedAt === null || checkedAt === undefined) &&
    value['reason'] === 'NO_PROBE'
  return unprobed
    ? { id, name, status, probed: false, checkedAt: undefined, link: linkOf(value) }
    : fail(`health of ${id}`)
}

/** GET /admin/system/consoles: exactly Flink, Grafana and Prometheus, in that order. */
export function systemConsolesOf(data: unknown): ConsoleEntry[] {
  if (!Array.isArray(data) || data.length !== ORDER.length) return fail('console directory')
  return ORDER.map((id, index) => consoleOf(data[index], id))
}
