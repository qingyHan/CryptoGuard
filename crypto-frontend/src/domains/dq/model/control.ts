/**
 * The control plane of data quality: the incident the backend raises from quarantine pressure and source
 * health, the automatic remediation it plans, an operator's manual override, the acknowledgement of the
 * incident, and whether the collector carried the plan out (autonomy). Every field the backend leaves
 * out is undefined, shown as unknown; a push or a write's answer is laid over what was read field by
 * field, as the backend sends whole objects but a push may carry only part of one.
 */

export interface DqIncident {
  /** PASS, WATCH, ALERT, STARTING, UNKNOWN. */
  status: string | undefined
  severity: string | undefined
  statusReason: string | undefined
  /** OPEN, MITIGATING, RECOVERING, CLOSED. */
  lifecycleStatus: string | undefined
  lifecycleReason: string | undefined
  operatorActionRequired: boolean | undefined
  recentQuarantinedEvents: number | undefined
  updatedAt: number | undefined
}

interface Plan {
  active: boolean | undefined
  /** NONE, SUPPRESS_SYMBOLS, REDUCE_LOAD_AND_SUPPRESS_SYMBOLS, PAUSE_EXCHANGE_AND_REDUCE_LOAD. */
  action: string | undefined
  /** NONE, SYMBOL, EXCHANGE. */
  scope: string | undefined
  exchange: string | undefined
  suppressedSymbols: readonly string[] | undefined
  forceLoadShedding: boolean | undefined
  pauseExchange: boolean | undefined
  updatedAt: number | undefined
  expireAt: number | undefined
}

export interface DqRemediation extends Plan {
  reason: string | undefined
}

export interface DqManualOverride extends Plan {
  operator: string | undefined
  note: string | undefined
  ticketId: string | undefined
}

export interface DqAcknowledgement {
  active: boolean | undefined
  operator: string | undefined
  note: string | undefined
  ticketId: string | undefined
  incidentStatus: string | undefined
  incidentReason: string | undefined
  updatedAt: number | undefined
  expireAt: number | undefined
}

export interface DqAutonomy {
  ready: boolean | undefined
  /** PASS or FAIL. */
  status: string | undefined
  remediationActive: boolean | undefined
  collectorReachable: boolean | undefined
  collectorCommandObserved: boolean | undefined
  collectorCompliant: boolean | undefined
  collectorRole: string | undefined
  expectedAction: string | undefined
  expectedExchange: string | undefined
  expectedSuppressedSymbols: readonly string[]
  observedActiveSymbols: readonly string[]
  reasons: readonly string[]
}

export interface DqControl {
  incident: DqIncident
  remediation: DqRemediation
  manualOverride: DqManualOverride
  acknowledgement: DqAcknowledgement
}

/** What a push or a write brings; a field it does not carry is undefined and leaves the field alone. */
export interface DqControlPatch {
  incident?: Partial<DqIncident>
  remediation?: Partial<DqRemediation>
  manualOverride?: Partial<DqManualOverride>
  acknowledgement?: Partial<DqAcknowledgement>
}

/** `base` with every field `patch` carries. */
function overlay<T extends object>(base: T, patch: Partial<T> | undefined): T {
  const result = { ...base }
  if (patch === undefined) return result
  for (const key in patch) {
    const value = patch[key]
    if (value !== undefined) result[key] = value
  }
  return result
}

/** `control` with `patch` laid over it, part by part and field by field. */
export function withPatch(control: DqControl, patch: DqControlPatch): DqControl {
  return {
    incident: overlay(control.incident, patch.incident),
    remediation: overlay(control.remediation, patch.remediation),
    manualOverride: overlay(control.manualOverride, patch.manualOverride),
    acknowledgement: overlay(control.acknowledgement, patch.acknowledgement),
  }
}

/** Two patches as one, the later winning field by field. */
export function joinPatches(earlier: DqControlPatch, later: DqControlPatch): DqControlPatch {
  return {
    incident: overlay(earlier.incident ?? {}, later.incident),
    remediation: overlay(earlier.remediation ?? {}, later.remediation),
    manualOverride: overlay(earlier.manualOverride ?? {}, later.manualOverride),
    acknowledgement: overlay(earlier.acknowledgement ?? {}, later.acknowledgement),
  }
}

const upper = (text: string | undefined): string => text?.trim().toUpperCase() ?? ''

/** How serious a part of the control plane looks: the colour repeats what its words say. */
export type ControlTone = 'critical' | 'warning' | 'calm'

export const incidentTone = (incident: DqIncident): ControlTone =>
  upper(incident.status) === 'ALERT' ? 'critical' : upper(incident.status) === 'WATCH' ? 'warning' : 'calm'

export function lifecycleTone(incident: DqIncident): ControlTone {
  const lifecycle = upper(incident.lifecycleStatus)
  if (lifecycle === 'OPEN' && incident.operatorActionRequired === true) return 'critical'
  return ['OPEN', 'MITIGATING', 'RECOVERING'].includes(lifecycle) ? 'warning' : 'calm'
}

/** An automatic plan that sheds load stops part of the collection. */
export function remediationTone(plan: DqRemediation): ControlTone {
  if (plan.active !== true) return 'calm'
  return plan.forceLoadShedding === true ? 'critical' : 'warning'
}

/** A manual override that pauses an exchange stops all of its collection. */
export function overrideTone(override: DqManualOverride): ControlTone {
  if (override.active !== true) return 'calm'
  return override.pauseExchange === true ? 'critical' : 'warning'
}

export function autonomyTone(autonomy: DqAutonomy): ControlTone {
  const status = upper(autonomy.status)
  if (status === 'FAIL') return 'critical'
  return autonomy.remediationActive === true && status !== 'PASS' ? 'warning' : 'calm'
}

/** How long until `expireAt`, in whole minutes (at least 1 while it holds); undefined when it does not hold. */
export function minutesLeft(expireAt: number | undefined, now: number): number | undefined {
  if (expireAt === undefined || expireAt <= now) return undefined
  return Math.max(1, Math.ceil((expireAt - now) / 60_000))
}

/**
 * Whether someone has to act now, and why: the answer the page leads with. A manual override in force
 * comes first (it changes what the collector does), then a collector that did not carry out the plan,
 * then an incident waiting for acknowledgement, then an automatic remediation in force.
 */
export type Verdict =
  | { kind: 'override'; minutes: number | undefined }
  | { kind: 'collector' }
  | { kind: 'acknowledge' }
  | { kind: 'evidence-pending' }
  | { kind: 'remediation' }
  | { kind: 'none' }
  | { kind: 'unknown' }

export function verdictOf(control: DqControl, autonomy: DqAutonomy | undefined, now: number): Verdict {
  if (control.manualOverride.active === true)
    return { kind: 'override', minutes: minutesLeft(control.manualOverride.expireAt, now) }
  if (upper(autonomy?.status) === 'FAIL') return { kind: 'collector' }
  const evidencePending = ['UNKNOWN', 'STARTING'].includes(upper(control.incident.status))
  if (evidencePending && control.remediation.active === true) return { kind: 'evidence-pending' }
  if (control.incident.operatorActionRequired === true && control.acknowledgement.active !== true)
    return { kind: 'acknowledge' }
  if (control.remediation.active === true) return { kind: 'remediation' }
  return evidencePending || control.incident.status === undefined ? { kind: 'unknown' } : { kind: 'none' }
}
