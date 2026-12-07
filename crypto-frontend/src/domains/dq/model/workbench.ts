/**
 * What `GET /analysis/dq/quarantine` brings in one read — the 24-hour summary and top reasons (fixed by
 * the backend: they do not follow the conditions), the quarantined rows (which do), the control plane
 * and its audit trails — and the other DQ answers: the autonomy check, a write's answer and a pushed
 * incident. Responses are checked strictly: a flag that is not a boolean (`'false'`, `0`), a list of
 * names that holds something else, or a list of entries that holds a non-object makes the whole answer
 * unusable, so a broken answer never passes for a reassuring one.
 */
import {
  booleanIn,
  countIn,
  isRecord,
  momentIn,
  numberIn,
  recordAt,
  recordsIn,
  textIn,
  textsIn,
  type Fields,
} from '@/shared/lib/fields'

import { reasonCodeOf } from './codes'
import {
  withPatch,
  type DqAcknowledgement,
  type DqAutonomy,
  type DqControl,
  type DqControlPatch,
  type DqIncident,
  type DqManualOverride,
  type DqRemediation,
} from './control'
import { remediationFrom, remediationPatchFrom } from './remediation'
import { rowFromRead, type QuarantineRow } from './quarantine'
import type { AuditTrails } from './timeline'

const FLAGS = [
  'active',
  'forceLoadShedding',
  'pauseExchange',
  'ready',
  'remediationActive',
  'collectorReachable',
  'collectorCommandObserved',
  'collectorCompliant',
] as const
const NAME_LISTS = ['suppressedSymbols', 'expectedSuppressedSymbols', 'observedActiveSymbols', 'reasons'] as const
const ENTRY_LISTS = [
  'items',
  'topReasons',
  'lifecycleHistory',
  'remediationHistory',
  'manualOverrideHistory',
  'acknowledgementHistory',
] as const
const PARTS = [
  'summary',
  'incident',
  'remediation',
  'manualOverride',
  'acknowledgement',
  'observedDqRemediation',
  'gapReport',
] as const

/** Why `fields` cannot be used, or undefined when it can. Parts are checked as deeply as they nest. */
function flawOf(fields: Fields, path: string): string | undefined {
  for (const name of FLAGS) {
    if (name in fields && typeof fields[name] !== 'boolean') return `${path}${name} is not a boolean`
  }
  for (const name of NAME_LISTS) {
    const value = fields[name]
    if (name in fields && !(Array.isArray(value) && value.every((item: unknown) => typeof item === 'string')))
      return `${path}${name} is not a list of names`
  }
  for (const name of ENTRY_LISTS) {
    const value = fields[name]
    if (name in fields && !(Array.isArray(value) && value.every(isRecord)))
      return `${path}${name} is not a list of objects`
  }
  for (const name of PARTS) {
    if (!(name in fields)) continue
    const value = fields[name]
    if (!isRecord(value)) return `${path}${name} is not an object`
    const flaw = flawOf(value, `${path}${name}.`)
    if (flaw !== undefined) return flaw
  }
  return undefined
}

/** `data` as checked DQ fields, or a TypeError saying what is wrong with it. */
function checked(data: unknown, what: string): Fields {
  if (!isRecord(data)) throw new TypeError(`The ${what} response is not an object.`)
  const flaw = flawOf(data, '')
  if (flaw !== undefined) throw new TypeError(`The ${what} response is invalid: ${flaw}.`)
  return data
}

function incidentOf(fields: Fields): DqIncident {
  return {
    status: textIn(fields, 'status'),
    severity: textIn(fields, 'severity'),
    statusReason: textIn(fields, 'statusReason'),
    lifecycleStatus: textIn(fields, 'lifecycleStatus'),
    lifecycleReason: textIn(fields, 'lifecycleReason'),
    operatorActionRequired: booleanIn(fields, 'operatorActionRequired'),
    recentQuarantinedEvents: countIn(fields, 'recentQuarantinedEvents'),
    updatedAt: momentIn(fields, 'updatedAt'),
  }
}

/** A list of names, or unknown when the part does not carry it (so a patch leaves it alone). */
const namesOf = (fields: Fields, name: string): string[] | undefined =>
  Array.isArray(fields[name]) ? textsIn(fields, name) : undefined

function manualOverrideOf(fields: Fields): DqManualOverride {
  return {
    active: booleanIn(fields, 'active'),
    action: textIn(fields, 'action'),
    scope: textIn(fields, 'scope'),
    exchange: typeof fields['exchange'] === 'string' ? fields['exchange'].trim().toUpperCase() : undefined,
    suppressedSymbols: namesOf(fields, 'suppressedSymbols'),
    forceLoadShedding: booleanIn(fields, 'forceLoadShedding'),
    pauseExchange: booleanIn(fields, 'pauseExchange'),
    updatedAt: momentIn(fields, 'updatedAt'),
    expireAt: momentIn(fields, 'expireAt'),
    operator: textIn(fields, 'operator'),
    note: textIn(fields, 'note'),
    ticketId: textIn(fields, 'ticketId'),
  }
}

function acknowledgementOf(fields: Fields): DqAcknowledgement {
  return {
    active: booleanIn(fields, 'active'),
    operator: textIn(fields, 'operator'),
    note: textIn(fields, 'note'),
    ticketId: textIn(fields, 'ticketId'),
    incidentStatus: textIn(fields, 'incidentStatus'),
    incidentReason: textIn(fields, 'incidentReason'),
    updatedAt: momentIn(fields, 'updatedAt'),
    expireAt: momentIn(fields, 'expireAt'),
  }
}

interface DqSummary {
  quarantined24h: number | undefined
  total: number | undefined
  affectedSymbols: number | undefined
  affectedSources: number | undefined
  /** Over an empty day, unknown rather than 0. */
  avgRejectedScore: number | undefined
  latestAt: number | undefined
}

interface TopReason {
  code: string
  count: number | undefined
  symbols: number | undefined
}

export interface DqWorkbench {
  summary: DqSummary
  topReasons: readonly TopReason[]
  rows: readonly QuarantineRow[]
  control: DqControl
  trails: AuditTrails
}

/** A read of the workbench, with when it was asked for: pushes that arrived after that are newer than it. */
export interface DqRead {
  readSequence: number
  askedAt: number
  workbench: DqWorkbench
}

/** A read with a write's answer laid over its control plane. */
export const withAnswer = (read: DqRead, patch: DqControlPatch): DqRead => ({
  ...read,
  workbench: { ...read.workbench, control: withPatch(read.workbench.control, patch) },
})

function summaryOf(fields: Fields): DqSummary {
  const quarantined24h = countIn(fields, 'quarantined_last_24h')
  return {
    quarantined24h,
    total: countIn(fields, 'total_quarantined'),
    affectedSymbols: countIn(fields, 'affected_symbols'),
    affectedSources: countIn(fields, 'affected_sources'),
    avgRejectedScore: quarantined24h === 0 ? undefined : numberIn(fields, 'avg_rejected_dq_score'),
    latestAt: momentIn(fields, 'latest_quarantined_at'),
  }
}

/** `GET /analysis/dq/quarantine`. */
export function workbenchFrom(data: unknown): DqWorkbench {
  const fields = checked(data, 'DQ quarantine')
  return {
    summary: summaryOf(recordAt(fields, 'summary')),
    topReasons: recordsIn(fields, 'topReasons').flatMap((row) => {
      const code = textIn(row, 'reason_code')
      return code === undefined
        ? []
        : [
            {
              code: reasonCodeOf(code),
              count: countIn(row, 'rejected_count'),
              symbols: countIn(row, 'affected_symbols'),
            },
          ]
    }),
    rows: recordsIn(fields, 'items').flatMap((row) => rowFromRead(row) ?? []),
    control: {
      incident: incidentOf(recordAt(fields, 'incident')),
      remediation: remediationFrom(recordAt(fields, 'remediation')),
      manualOverride: manualOverrideOf(recordAt(fields, 'manualOverride')),
      acknowledgement: acknowledgementOf(recordAt(fields, 'acknowledgement')),
    },
    trails: {
      lifecycle: recordsIn(fields, 'lifecycleHistory'),
      remediation: recordsIn(fields, 'remediationHistory'),
      manual: recordsIn(fields, 'manualOverrideHistory'),
      acknowledgement: recordsIn(fields, 'acknowledgementHistory'),
    },
  }
}

/** `GET /monitor/dq/autonomy`. */
export function autonomyFrom(data: unknown): DqAutonomy {
  const fields = checked(data, 'DQ autonomy')
  const observed = recordAt(fields, 'observedDqRemediation')
  const observedPlan = 'measures' in observed ? remediationFrom(observed) : undefined
  const evaluatedAt = fields['evaluatedAt']
  return {
    ready: booleanIn(fields, 'ready'),
    status: textIn(fields, 'status'),
    remediationActive: booleanIn(fields, 'remediationActive'),
    collectorReachable: booleanIn(fields, 'collectorReachable'),
    collectorCommandObserved: booleanIn(fields, 'collectorCommandObserved'),
    collectorCompliant: booleanIn(fields, 'collectorCompliant'),
    collectorRole: textIn(fields, 'collectorRole'),
    expectedAction: textIn(fields, 'expectedAction'),
    expectedExchange: textIn(fields, 'expectedExchange'),
    expectedSuppressedSymbols: textsIn(fields, 'expectedSuppressedSymbols'),
    observedActiveSymbols: textsIn(fields, 'observedActiveSymbols'),
    reasons: textsIn(fields, 'reasons'),
    observedMeasures: observedPlan?.measures,
    evaluatedAt:
      typeof evaluatedAt === 'number' && Number.isSafeInteger(evaluatedAt) && evaluatedAt > 0 ? evaluatedAt : undefined,
  }
}

/** The answer of a manual override or its release: the override now in force. */
export function overrideAnswerFrom(data: unknown): DqControlPatch {
  return { manualOverride: manualOverrideOf(checked(data, 'DQ manual override')) }
}

/** The answer of an acknowledgement. */
export function acknowledgementAnswerFrom(data: unknown): DqControlPatch {
  return { acknowledgement: acknowledgementOf(checked(data, 'DQ acknowledgement')) }
}

/**
 * A pushed incident (`DqIncidentRealtimePayloads`): the incident's own fields with the remediation,
 * manual override and acknowledgement inside. One without a status, or that fails the checks, is
 * dropped whole; the push's own markers (`type`, `triggerType`) are not incident state.
 */
export function incidentPushFrom(message: unknown): DqControlPatch | undefined {
  if (!isRecord(message) || textIn(message, 'status') === undefined || flawOf(message, '') !== undefined)
    return undefined
  const part = (name: string): Fields | undefined => (isRecord(message[name]) ? message[name] : undefined)
  const remediation = part('remediation')
  const manualOverride = part('manualOverride')
  const acknowledgement = part('acknowledgement')
  let remediationPatch: Partial<DqRemediation> | undefined
  try {
    remediationPatch = remediation === undefined ? undefined : remediationPatchFrom(remediation)
  } catch (error) {
    if (error instanceof TypeError) return undefined
    throw error
  }
  return {
    incident: incidentOf(message),
    ...(remediationPatch === undefined ? {} : { remediation: remediationPatch }),
    ...(manualOverride === undefined ? {} : { manualOverride: manualOverrideOf(manualOverride) }),
    ...(acknowledgement === undefined ? {} : { acknowledgement: acknowledgementOf(acknowledgement) }),
  }
}
