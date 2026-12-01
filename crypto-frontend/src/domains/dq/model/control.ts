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
  /** Display summary; execution scope and deadlines come from individual measures. */
  action: string | undefined
  /** NONE, SYMBOL, EXCHANGE, GLOBAL, MULTIPLE. */
  scope: string | undefined
  exchange: string | undefined
  suppressedSymbols: readonly string[] | undefined
  forceLoadShedding: boolean | undefined
  pauseExchange: boolean | undefined
  updatedAt: number | undefined
  expireAt: number | undefined
}

export interface DqRemediation extends Plan {
  origin: 'AUTOMATIC' | 'MANUAL' | undefined
  reason: string | undefined
  measures: readonly DqMeasure[] | undefined
  evaluatedAt: number | undefined
  evidence: DqRemediationEvidence | undefined
}

type DqMeasureKind = 'SUPPRESS_SYMBOLS' | 'REDUCE_LOAD' | 'PAUSE_EXCHANGE'

export interface DqMeasure {
  kind: DqMeasureKind
  /** Blank means all sources, only for suppression and global reduction. */
  exchange: string
  suppressedSymbols: readonly string[]
  issuedAt: number
  expireAt: number
}

export interface DqRemediationEvidence {
  pressure: 'ACTIVE' | 'INACTIVE' | 'UNKNOWN' | 'DISABLED'
  targets: 'OBSERVED' | 'EMPTY' | 'UNAVAILABLE' | 'NOT_REQUIRED'
  exchange: string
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
  /** Local ordering of request starts and writes; independent of server and browser clocks. */
  readSequence?: number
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
  observedMeasures: readonly DqMeasure[] | undefined
  evaluatedAt: number | undefined
}

/** A previous PASS cannot confirm a later plan, even when their aggregate action is the same. */
export function autonomyForControl(
  control: DqControl | undefined,
  check: DqAutonomy | undefined,
  now: number,
  readsAfterWrite = true,
): DqAutonomy | undefined {
  if (check === undefined) return check
  if (readsAfterWrite && check.status !== 'PASS') return check
  const plan = control?.remediation
  const measures = plan?.measures
  const matches =
    readsAfterWrite &&
    control !== undefined &&
    manualIntentMatches(control) &&
    check.ready === true &&
    check.collectorCompliant === true &&
    plan !== undefined &&
    measures !== undefined &&
    sameMeasures(measures, check.observedMeasures) &&
    measures.every((measure) => measure.expireAt > now) &&
    check.evaluatedAt !== undefined &&
    plan.updatedAt !== undefined &&
    check.evaluatedAt >= plan.updatedAt
  if (matches) return check
  return {
    ...check,
    ready: false,
    status: 'PENDING',
    collectorCompliant: undefined,
    collectorCommandObserved: undefined,
    expectedAction: plan?.action,
    expectedExchange: plan?.exchange,
    expectedSuppressedSymbols: plan?.suppressedSymbols ?? [],
    remediationActive: plan?.active,
    reasons: [readsAfterWrite ? 'planAwaitingObservation' : 'controlWriteAwaitingVerification'],
  }
}

function manualIntentMatches({ remediation, manualOverride: manual }: DqControl): boolean {
  if (manual.active === undefined) return false
  if (!manual.active)
    return remediation.origin === 'AUTOMATIC' || (remediation.origin === 'MANUAL' && remediation.active === false)
  if (
    manual.updatedAt === undefined ||
    manual.expireAt === undefined ||
    manual.suppressedSymbols === undefined ||
    manual.forceLoadShedding === undefined ||
    manual.pauseExchange === undefined ||
    remediation.origin !== 'MANUAL'
  )
    return false
  const expected: DqMeasure[] = []
  const lifetime = { issuedAt: manual.updatedAt, expireAt: manual.expireAt }
  if (manual.suppressedSymbols.length > 0 && manual.exchange === undefined) return false
  if (manual.suppressedSymbols.length > 0)
    expected.push({
      ...lifetime,
      kind: 'SUPPRESS_SYMBOLS',
      exchange: manual.exchange ?? '',
      suppressedSymbols: manual.suppressedSymbols,
    })
  if (manual.forceLoadShedding) expected.push({ ...lifetime, kind: 'REDUCE_LOAD', exchange: '', suppressedSymbols: [] })
  if (manual.pauseExchange) {
    if (manual.exchange === undefined || manual.exchange === '') return false
    expected.push({ ...lifetime, kind: 'PAUSE_EXCHANGE', exchange: manual.exchange, suppressedSymbols: [] })
  }
  return expected.length > 0 && sameMeasures(expected, remediation.measures)
}

function sameMeasures(expected: readonly DqMeasure[], observed: readonly DqMeasure[] | undefined): boolean {
  return (
    observed !== undefined &&
    expected.length === observed.length &&
    expected.every((measure) =>
      observed.some(
        (other) =>
          measure.kind === other.kind &&
          measure.exchange === other.exchange &&
          measure.issuedAt === other.issuedAt &&
          measure.expireAt === other.expireAt &&
          measure.suppressedSymbols.length === other.suppressedSymbols.length &&
          measure.suppressedSymbols.every((symbol) => other.suppressedSymbols.includes(symbol)),
      ),
    )
  )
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

/** Evaluation time orders complete observations; issue time may decrease when a newer lease expires. */
function isOlderSnapshot(base: Partial<DqRemediation> | undefined, patch: Partial<DqRemediation> | undefined): boolean {
  return (
    patch?.measures !== undefined &&
    patch.evaluatedAt !== undefined &&
    base?.evaluatedAt !== undefined &&
    patch.evaluatedAt < base.evaluatedAt
  )
}

/** `control` with `patch` laid over it, part by part and field by field. */
export function withPatch(control: DqControl, patch: DqControlPatch): DqControl {
  if (isOlderSnapshot(control.remediation, patch.remediation)) return control
  const remediation = patch.remediation
  return {
    incident: overlay(control.incident, patch.incident),
    remediation:
      remediation?.measures === undefined
        ? overlay(control.remediation, remediation)
        : { ...control.remediation, ...remediation },
    manualOverride: overlay(control.manualOverride, patch.manualOverride),
    acknowledgement: overlay(control.acknowledgement, patch.acknowledgement),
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
  | { kind: 'expiry-pending' }
  | { kind: 'remediation' }
  | { kind: 'none' }
  | { kind: 'unknown' }

export function verdictOf(control: DqControl, autonomy: DqAutonomy | undefined, now: number): Verdict {
  const { remediation, manualOverride } = control
  const manualExpired =
    manualOverride.active === true && manualOverride.expireAt !== undefined && manualOverride.expireAt <= now
  if (control.manualOverride.active === true && !manualExpired)
    return { kind: 'override', minutes: minutesLeft(control.manualOverride.expireAt, now) }
  if (upper(autonomy?.status) === 'FAIL') return { kind: 'collector' }
  if (manualOverride.active === undefined) return { kind: 'unknown' }
  if (manualExpired || remediation.measures?.some((measure) => measure.expireAt <= now) === true)
    return { kind: 'expiry-pending' }
  const evidencePending =
    ['UNKNOWN', 'STARTING'].includes(upper(control.incident.status)) ||
    remediation.evidence?.pressure === 'UNKNOWN' ||
    (remediation.evidence?.pressure === 'ACTIVE' && ['EMPTY', 'UNAVAILABLE'].includes(remediation.evidence.targets))
  if (evidencePending && control.remediation.active === true) return { kind: 'evidence-pending' }
  if (control.incident.operatorActionRequired === true && control.acknowledgement.active !== true)
    return { kind: 'acknowledge' }
  if (control.remediation.active === true) return { kind: 'remediation' }
  return evidencePending || control.incident.status === undefined ? { kind: 'unknown' } : { kind: 'none' }
}
