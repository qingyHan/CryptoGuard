import { describe, expect, it } from 'vitest'

import {
  acknowledgeErrors,
  autonomyTone,
  autonomyForControl,
  exchangeName,
  incidentTone,
  lifecycleTone,
  minutesLeft,
  overrideTone,
  reasonMeaning,
  remediationTone,
  remediationFrom,
  measureText,
  sigmaTone,
  dqAddressOf,
  dqSearchOf,
  incidentPushFrom,
  matches,
  mergeRows,
  overrideConsequence,
  overrideErrors,
  reasonName,
  reasonText,
  releaseErrors,
  rowFromPush,
  stateText,
  symbolsOf,
  timelineOf,
  verdictOf,
  withAnswer,
  withPatch,
  withPushedRow,
  type DqAutonomy,
  type DqControl,
  type DqRemediation,
  type OverrideDraft,
  type QuarantineRow,
} from '@/domains/dq'
import { acknowledgeBody, overrideBody, releaseBody } from '@/domains/dq/model/commands'
import { requestParams, rowFromRead } from '@/domains/dq/model/quarantine'
import { triggerText } from '@/domains/dq/model/codes'
import { suspectFrom, suspectParams } from '@/domains/dq/model/suspect'
import {
  acknowledgementAnswerFrom,
  autonomyFrom,
  overrideAnswerFrom,
  workbenchFrom,
} from '@/domains/dq/model/workbench'
import { sample, type SampleName } from '@test/fixtures/samples'
import { measureSnapshot } from '@test/fixtures/dq-control'

/** The `data` of a sample. */
function dataOf(name: SampleName): Record<string, unknown> {
  const { body } = sample(name)
  if (typeof body !== 'object' || body === null || !('data' in body)) throw new TypeError(`${name} has no data.`)
  const { data } = body
  if (typeof data !== 'object' || data === null || Array.isArray(data))
    throw new TypeError(`${name} data is not an object.`)
  return { ...data }
}

/** A pushed row, as `DqRejectedTradeEvent` is sent, with `fields` set. */
function pushed(fields: Readonly<Record<string, unknown>> = {}): QuarantineRow {
  const row = rowFromPush({
    stdSymbol: 'BTC-USDT',
    sourceExchange: 'binance',
    reasonCode: 'LATENCY_SPIKE',
    quarantinedAt: Date.parse('2026-10-27T08:20:00Z'),
    ...fields,
  })
  if (row === undefined) throw new TypeError('The push was not read.')
  return row
}

/** Reading the captured workbench after `change`. */
function broken(change: (data: Record<string, unknown>) => void): () => unknown {
  const data = dataOf('dq/quarantine.captured')
  change(data)
  return () => workbenchFrom(data)
}

/** A moment `n` seconds into 2026-10-27 (UTC). */
const at = (n: number): number => Date.parse('2026-10-27T00:00:00Z') + n * 1000
const controlAt = (n: number): number => Date.parse('2026-10-27T09:00:00Z') + n * 1000

const control = (): DqControl => workbenchFrom(dataOf('dq/quarantine.captured')).control

const autonomy = (fields: Partial<DqAutonomy> = {}): DqAutonomy => ({
  ...autonomyFrom(dataOf('dq/autonomy.captured')),
  ...fields,
})

const checkPlan = (
  plan: DqRemediation | undefined,
  check: DqAutonomy | undefined,
  now: number,
): DqAutonomy | undefined =>
  autonomyForControl(plan === undefined ? undefined : { ...control(), remediation: plan }, check, now)

describe('dq · independent measure contract', () => {
  const suppression = {
    kind: 'SUPPRESS_SYMBOLS',
    exchange: 'BINANCE',
    suppressedSymbols: ['BTC-USDT'],
    issuedAt: controlAt(0),
    expireAt: controlAt(300),
  } as const
  const reduction = {
    kind: 'REDUCE_LOAD',
    exchange: '',
    suppressedSymbols: [],
    issuedAt: controlAt(120),
    expireAt: controlAt(420),
  } as const

  it('keeps the original target deadline while known global reduction gets its own lease', () => {
    const plan = remediationFrom(
      measureSnapshot([suppression, reduction], {
        evidence: { pressure: 'ACTIVE', targets: 'UNAVAILABLE', exchange: 'BINANCE' },
        active: false,
        exchange: 'OKX',
        suppressedSymbols: [],
        expireAt: controlAt(420),
      }),
    )
    expect(plan).toMatchObject({
      active: true,
      scope: 'MULTIPLE',
      exchange: undefined,
      suppressedSymbols: ['BTC-USDT'],
    })
    expect(plan.measures).toEqual([suppression, reduction])
    expect(plan.measures?.map(measureText)).toEqual(['Binance · 抑制交易对 BTC-USDT', '各交易所 · 全局降载'])
    const current = withPatch(control(), {
      incident: { status: 'ALERT', operatorActionRequired: false },
      remediation: plan,
    })
    expect(verdictOf(current, autonomy(), controlAt(121))).toEqual({ kind: 'evidence-pending' })
    expect(verdictOf(current, autonomy(), controlAt(301))).toEqual({ kind: 'expiry-pending' })
  })

  it.each([
    { protocolVersion: 1 },
    { origin: 'UNSUPPORTED' },
    { measures: {} },
    { measures: [null] },
    { measures: [{ ...suppression, kind: 'UNRECOGNIZED' }] },
    { measures: [{ ...suppression, expireAt: String(controlAt(300)) }] },
    { measures: [{ ...suppression, expireAt: 1.5 }] },
    { measures: [{ ...suppression, issuedAt: -1 }] },
    { measures: [{ ...suppression, expireAt: Number.MAX_SAFE_INTEGER }] },
    { measures: [{ ...suppression, exchange: null }] },
    { measures: [{ ...suppression, exchange: 'binance' }] },
    { measures: [{ ...suppression, suppressedSymbols: null }] },
    { measures: [{ ...suppression, suppressedSymbols: ['BTC-USDT', 'BTC-USDT'] }] },
    { measures: [{ ...suppression, suppressedSymbols: [''] }] },
    { measures: [{ ...suppression, suppressedSymbols: [1] }] },
    { measures: [{ ...suppression, issuedAt: controlAt(301) }] },
    { measures: [{ ...suppression, suppressedSymbols: [] }] },
    { measures: [suppression, suppression] },
    { measures: [{ ...reduction, exchange: 'BINANCE' }] },
    { measures: [{ ...reduction, suppressedSymbols: ['BTC-USDT'] }] },
    { measures: [{ ...suppression, kind: 'PAUSE_EXCHANGE', exchange: '', suppressedSymbols: [] }] },
    { evaluatedAt: controlAt(301) },
    { expireAt: controlAt(400) },
    { updatedAt: controlAt(1), evaluatedAt: controlAt(0) },
    { evidence: { pressure: 'UNKNOWN', targets: 'UNAVAILABLE' } },
    { evidence: null },
    { evidence: { pressure: 'NEW', targets: 'NOT_REQUIRED', exchange: '' } },
    { evidence: { pressure: 'ACTIVE', targets: 'NEW', exchange: '' } },
    { evidence: { pressure: 'ACTIVE', targets: 'OBSERVED', exchange: '' } },
  ])('rejects malformed control without dropping its broken measures: %j', (patch) => {
    const wire = { ...measureSnapshot([suppression]), ...patch }
    expect(() => remediationFrom(wire)).toThrow(TypeError)
    expect(incidentPushFrom({ status: 'ALERT', remediation: wire })).toBeUndefined()
  })

  it('replaces the whole measure set, clears with an empty set, and preserves it for metadata-only pushes', () => {
    const base = withPatch(control(), { remediation: remediationFrom(measureSnapshot([suppression, reduction])) })
    const metadata = incidentPushFrom({ status: 'ALERT', remediation: { reason: 'waiting' } })
    const replace = incidentPushFrom({ status: 'ALERT', remediation: measureSnapshot([reduction]) })
    const clear = incidentPushFrom({
      status: 'PASS',
      remediation: measureSnapshot([], { updatedAt: controlAt(121), evaluatedAt: controlAt(121) }),
    })
    expect(withPatch(base, metadata ?? {}).remediation.measures).toEqual([suppression, reduction])
    expect(withPatch(base, replace ?? {}).remediation.measures).toEqual([reduction])
    expect(withPatch(base, clear ?? {}).remediation).toMatchObject({ active: false, measures: [] })
    expect(incidentPushFrom({ status: 'PASS', remediation: { active: false } })).toBeUndefined()
    const single = withPatch(control(), { remediation: remediationFrom(measureSnapshot([suppression])) })
    const mixed = incidentPushFrom({ status: 'ALERT', remediation: measureSnapshot([suppression, reduction]) })
    expect(single.remediation.exchange).toBe('BINANCE')
    expect(withPatch(single, mixed ?? {}).remediation.exchange).toBeUndefined()
    expect(withPatch(single, clear ?? {}).remediation.exchange).toBeUndefined()
    const original = { remediation: single.remediation }
    for (const next of [mixed, clear]) {
      expect(next).toBeDefined()
      const result = [original, next ?? {}, metadata ?? {}].reduce<DqControl>(withPatch, single).remediation
      expect(result.exchange).toBeUndefined()
      expect(result.measures).toEqual(next?.remediation?.measures)
      expect(result.reason).toBe('waiting')
    }
    expect(incidentPushFrom({ status: 'PASS', remediation: {} })?.remediation).toEqual({})
    const evidenceOnly = incidentPushFrom({
      status: 'ALERT',
      remediation: {
        evidence: { pressure: 'UNKNOWN', targets: 'UNAVAILABLE', exchange: 'BINANCE' },
      },
    })
    expect(withPatch(single, evidenceOnly ?? {}).remediation.evidence?.pressure).toBe('UNKNOWN')
    expect(() => remediationFrom({ reason: 'metadata-only' })).toThrow(TypeError)
    expect(() => remediationFrom({})).toThrow(TypeError)
  })

  it.each([
    { measures: [], action: 'NONE', scope: 'NONE', exchange: undefined },
    { measures: [reduction], action: 'REDUCE_LOAD', scope: 'GLOBAL', exchange: undefined },
    { measures: [{ ...suppression, exchange: '' }], action: 'SUPPRESS_SYMBOLS', scope: 'SYMBOL', exchange: '' },
    {
      measures: [suppression, { ...suppression, exchange: 'OKX' }],
      action: 'SUPPRESS_SYMBOLS',
      scope: 'MULTIPLE',
      exchange: undefined,
    },
    {
      measures: [{ ...suppression, kind: 'PAUSE_EXCHANGE', suppressedSymbols: [] }],
      action: 'PAUSE_EXCHANGE',
      scope: 'EXCHANGE',
      exchange: 'BINANCE',
    },
    {
      measures: [{ ...suppression, kind: 'PAUSE_EXCHANGE', suppressedSymbols: [] }, reduction],
      action: 'PAUSE_EXCHANGE_AND_REDUCE_LOAD',
      scope: 'MULTIPLE',
      exchange: undefined,
    },
  ])(
    'derives display summaries from authoritative scopes: $action / $scope',
    ({ measures, action, scope, exchange }) => {
      expect(remediationFrom(measureSnapshot(measures))).toMatchObject({ action, scope, exchange })
    },
  )

  it('does not use a former PASS to confirm a changed scope, target, issue time or expiry', () => {
    const plan = remediationFrom(measureSnapshot([suppression]))
    const check = autonomy({
      status: 'PASS',
      collectorCompliant: true,
      observedMeasures: [suppression],
      evaluatedAt: controlAt(1),
    })
    expect(checkPlan(plan, check, controlAt(2))).toBe(check)
    expect(checkPlan(plan, check, controlAt(301))).toMatchObject({
      status: 'PENDING',
      collectorCompliant: undefined,
    })
    for (const changed of [
      { ...suppression, exchange: 'OKX' },
      { ...suppression, suppressedSymbols: ['ETH-USDT'] },
      { ...suppression, issuedAt: controlAt(1) },
      { ...suppression, expireAt: controlAt(301) },
    ]) {
      expect(checkPlan(remediationFrom(measureSnapshot([changed])), check, controlAt(2))).toMatchObject({
        status: 'PENDING',
        collectorCompliant: undefined,
      })
    }
    expect(checkPlan(plan, autonomy({ status: 'FAIL' }), controlAt(2))?.status).toBe('FAIL')
    expect(checkPlan(plan, undefined, controlAt(2))).toBeUndefined()
    expect(checkPlan(undefined, check, controlAt(2))?.status).toBe('PENDING')
    expect(checkPlan(plan, { ...check, observedMeasures: undefined }, controlAt(2))?.status).toBe('PENDING')
    expect(checkPlan(plan, { ...check, observedMeasures: [] }, controlAt(2))?.status).toBe('PENDING')
    expect(checkPlan(plan, { ...check, evaluatedAt: undefined }, controlAt(2))?.status).toBe('PENDING')
    expect(checkPlan(plan, { ...check, ready: false }, controlAt(2))?.status).toBe('PENDING')
    expect(checkPlan(plan, { ...check, collectorCompliant: undefined }, controlAt(2))?.status).toBe('PENDING')
    const expired = withPatch(control(), { remediation: plan })
    expect(verdictOf(expired, autonomy({ status: 'FAIL' }), controlAt(301))).toEqual({ kind: 'collector' })
  })

  it('rejects a late older snapshot after REST or another push, comparing evaluation time rather than issue time', () => {
    const earlier = remediationFrom(measureSnapshot([suppression], { evaluatedAt: controlAt(1) }))
    const latest = remediationFrom(measureSnapshot([suppression, reduction], { evaluatedAt: controlAt(121) }))
    const read = withPatch(control(), { incident: { status: 'ALERT' }, remediation: latest })
    const obsolete = {
      incident: { status: 'WATCH' },
      remediation: earlier,
      manualOverride: { active: true },
      acknowledgement: { active: false },
    }
    expect(withPatch(read, obsolete)).toEqual(read)
    const fromPushes = [{ incident: read.incident, remediation: latest }, obsolete].reduce<DqControl>(
      withPatch,
      control(),
    )
    expect(fromPushes.remediation).toEqual(latest)
    expect(fromPushes.incident.status).toBe('ALERT')
    const olderWithSameIssued = { ...latest, evaluatedAt: controlAt(120) }
    expect(withPatch(read, { remediation: olderWithSameIssued }).remediation).toEqual(latest)

    const longLived = { ...suppression, expireAt: controlAt(400) }
    const shortLived = { ...reduction, expireAt: controlAt(250) }
    const beforeExpiry = remediationFrom(measureSnapshot([longLived, shortLived], { evaluatedAt: controlAt(220) }))
    const afterExpiry = remediationFrom(measureSnapshot([longLived], { evaluatedAt: controlAt(260) }))
    expect(afterExpiry.updatedAt).toBeLessThan(beforeExpiry.updatedAt ?? 0)
    expect(
      withPatch(withPatch(control(), { remediation: beforeExpiry }), { remediation: afterExpiry }).remediation,
    ).toEqual(afterExpiry)
  })

  it('retains independently issued and expired measures in the audit, rather than stamping the parent deadline on both', () => {
    const entry = timelineOf({
      lifecycle: [],
      manual: [],
      acknowledgement: [],
      remediation: [
        {
          previousMeasures: [suppression],
          measures: [suppression, reduction],
          updatedAt: controlAt(120),
        },
      ],
    })[0]
    expect(entry?.lines).toContain(
      `本次措施：Binance · 抑制交易对 BTC-USDT；发出 ${new Date(controlAt(0)).toISOString()}；计划到期 ${new Date(controlAt(300)).toISOString()}`,
    )
    expect(entry?.lines).toContain(
      `本次措施：各交易所 · 全局降载；发出 ${new Date(controlAt(120)).toISOString()}；计划到期 ${new Date(controlAt(420)).toISOString()}`,
    )
  })

  it('distinguishes an empty audit measure set from damaged evidence, keeping mixed scopes explicit', () => {
    const [entry] = timelineOf({
      lifecycle: [],
      manual: [],
      acknowledgement: [],
      remediation: [
        {
          previousMeasures: [],
          measures: [null],
          previousScope: 'MULTIPLE',
          scope: 'MULTIPLE',
          previousAction: 'REDUCE_LOAD_AND_SUPPRESS_SYMBOLS',
          action: 'REDUCE_LOAD',
        },
      ],
    })
    expect(entry?.lines).toContain('前态措施：无')
    expect(entry?.lines).toContain('本次措施：记录无效，无法确认范围与期限')
    expect(entry?.lines).toContain('全局降载 · 分项范围 / 多项措施')
    expect(entry?.lines).toContain('前态：降载并抑制 / 分项范围 → 全局降载 / 分项范围')
  })

  it('does not certify an unknown manual state or infer all-source suppression from a missing exchange', () => {
    const baseline = dataOf('dq/quarantine.captured')
    const check = autonomy({ observedMeasures: [], evaluatedAt: controlAt(1) })
    const unknown = workbenchFrom({ ...baseline, manualOverride: {} }).control
    expect(autonomyForControl(unknown, check, controlAt(2))?.status).toBe('PENDING')
    expect(verdictOf(unknown, undefined, controlAt(2))).toEqual({ kind: 'unknown' })
    const globalMeasure = { ...suppression, exchange: '' }
    const plan = measureSnapshot([globalMeasure], { origin: 'MANUAL' })
    const manual = {
      active: true,
      action: 'SUPPRESS_SYMBOLS',
      scope: 'SYMBOL',
      suppressedSymbols: ['BTC-USDT'],
      forceLoadShedding: false,
      pauseExchange: false,
      updatedAt: controlAt(0),
      expireAt: controlAt(300),
    }
    const matching = autonomy({ observedMeasures: [globalMeasure], evaluatedAt: controlAt(1) })
    const omitted = workbenchFrom({ ...baseline, remediation: plan, manualOverride: manual }).control
    expect(autonomyForControl(omitted, matching, controlAt(2))?.status).toBe('PENDING')
    const explicit = workbenchFrom({
      ...baseline,
      remediation: plan,
      manualOverride: { ...manual, exchange: '' },
    }).control
    expect(explicit.manualOverride.exchange).toBe('')
    expect(autonomyForControl(explicit, matching, controlAt(2))).toBe(matching)
  })

  it.each(['updatedAt', 'expireAt', 'suppressedSymbols', 'forceLoadShedding', 'pauseExchange'])(
    'requires the complete manual intent before inheriting a PASS: missing %s',
    (field) => {
      const lifetime = { issuedAt: controlAt(0), expireAt: controlAt(300) }
      const measure = {
        ...lifetime,
        kind: 'SUPPRESS_SYMBOLS',
        exchange: 'BINANCE',
        suppressedSymbols: ['BTC-USDT'],
      } as const
      const manual: Record<string, unknown> = {
        active: true,
        exchange: 'BINANCE',
        suppressedSymbols: ['BTC-USDT'],
        forceLoadShedding: false,
        pauseExchange: false,
        updatedAt: lifetime.issuedAt,
        expireAt: lifetime.expireAt,
      }
      delete manual[field]
      const parsed = workbenchFrom({
        ...dataOf('dq/quarantine.captured'),
        manualOverride: manual,
        remediation: measureSnapshot([measure], { origin: 'MANUAL' }),
      }).control
      expect(
        autonomyForControl(parsed, autonomy({ observedMeasures: [measure], evaluatedAt: controlAt(1) }), controlAt(2))
          ?.status,
      ).toBe('PENDING')
    },
  )

  it.each([
    { exchange: 'BINANCE', symbols: ['BTC-USDT'], reduce: false, pause: false },
    { exchange: '', symbols: ['BTC-USDT'], reduce: false, pause: false },
    { exchange: undefined, symbols: [], reduce: true, pause: false },
    { exchange: 'OKX', symbols: [], reduce: true, pause: true },
  ])(
    'confirms the actual manual scope and lifetime, not just a former automatic PASS: %j',
    ({ exchange, symbols, reduce, pause }) => {
      const issuedAt = controlAt(0)
      const expireAt = controlAt(300)
      const measures = [
        ...(symbols.length === 0
          ? []
          : [{ kind: 'SUPPRESS_SYMBOLS', exchange: exchange ?? '', suppressedSymbols: symbols, issuedAt, expireAt }]),
        ...(reduce ? [{ kind: 'REDUCE_LOAD', exchange: '', suppressedSymbols: [], issuedAt, expireAt }] : []),
        ...(pause
          ? [{ kind: 'PAUSE_EXCHANGE', exchange: exchange ?? '', suppressedSymbols: [], issuedAt, expireAt }]
          : []),
      ]
      const plan = remediationFrom(measureSnapshot(measures, { origin: 'MANUAL' }))
      const current = {
        ...control(),
        remediation: plan,
        manualOverride: {
          ...control().manualOverride,
          active: true,
          exchange,
          suppressedSymbols: symbols,
          forceLoadShedding: reduce,
          pauseExchange: pause,
          updatedAt: issuedAt,
          expireAt,
        },
      }
      const check = autonomy({ observedMeasures: plan.measures, evaluatedAt: issuedAt + 1 })
      expect(autonomyForControl(current, check, issuedAt + 2)).toBe(check)
      expect(autonomyForControl(current, check, issuedAt + 2, false)?.status).toBe('PENDING')
      expect(
        autonomyForControl(
          { ...current, manualOverride: { ...current.manualOverride, active: false } },
          check,
          issuedAt + 2,
        )?.status,
      ).toBe('PENDING')
      expect(
        autonomyForControl(
          { ...current, manualOverride: { ...current.manualOverride, expireAt: expireAt + 1 } },
          check,
          issuedAt + 2,
        )?.status,
      ).toBe('PENDING')
      expect(
        autonomyForControl(
          { ...current, manualOverride: { ...current.manualOverride, forceLoadShedding: undefined } },
          check,
          issuedAt + 2,
        )?.status,
      ).toBe('PENDING')
    },
  )
})

describe('dq · reading the workbench', () => {
  it('reads the captured workbench: the incident waiting for acknowledgement, nothing quarantined, three lifecycle changes', () => {
    const workbench = workbenchFrom(dataOf('dq/quarantine.captured'))
    expect(workbench.rows).toEqual([])
    expect(workbench.summary).toEqual({
      quarantined24h: 0,
      total: 0,
      affectedSymbols: 0,
      affectedSources: 0,
      avgRejectedScore: undefined,
      latestAt: undefined,
    })
    expect(workbench.control.incident).toMatchObject({
      status: 'WATCH',
      lifecycleStatus: 'OPEN',
      operatorActionRequired: true,
      recentQuarantinedEvents: 0,
    })
    expect(workbench.control.manualOverride).toMatchObject({ active: false, action: 'NONE', expireAt: undefined })
    expect(workbench.trails.lifecycle).toHaveLength(3)
  })

  it('reads quarantined rows with every column, keeping a score of 0 [E-Q7-41]', () => {
    const [first, second] = workbenchFrom(dataOf('dq/quarantine.ok')).rows
    expect(first).toMatchObject({
      symbol: 'BTC-USDT',
      exchange: 'binance',
      reasonCode: 'LATENCY_SPIKE',
      dqScore: 0.41,
      latencyMs: 4200,
      quarantinedAt: Date.parse('2026-10-27T08:10:05Z'),
      eventTime: Date.parse('2026-10-27T08:10:04Z'),
      tradeId: '5512301',
      price: 79776.1,
      stage: 'DWD_ETL',
      live: false,
    })
    expect(second).toMatchObject({ dqScore: 0, latencyMs: 0, price: 0 })
    expect(rowFromRead({ exchange: 'okx' })).toBeUndefined()
  })

  it('refuses an answer that is not an object, or whose flags, names or entries are not what they say [E-Q7-49]', () => {
    for (const data of [null, [], 'invalid']) expect(() => workbenchFrom(data)).toThrow(TypeError)
    expect(broken((data) => (data['remediation'] = { active: 'false' }))).toThrow('remediation.active is not a boolean')
    expect(broken((data) => (data['manualOverride'] = []))).toThrow('manualOverride is not an object')
    expect(broken((data) => (data['acknowledgement'] = { active: 1 }))).toThrow('acknowledgement.active')
    expect(broken((data) => (data['items'] = [1]))).toThrow('items is not a list of objects')
    expect(broken((data) => (data['incident'] = { reasons: [1] }))).toThrow('incident.reasons is not a list of names')
    expect(() => autonomyFrom({ ...dataOf('dq/autonomy.captured'), ready: 'true' })).toThrow(TypeError)
  })

  it('refuses a write answer whose state is not a real boolean, and reads a good one [E-Q7-50]', () => {
    expect(() => overrideAnswerFrom({ active: 'false' })).toThrow(TypeError)
    expect(() => acknowledgementAnswerFrom(null)).toThrow(TypeError)
    expect(overrideAnswerFrom(dataOf('dq/override.ok')).manualOverride).toMatchObject({
      active: true,
      action: 'PAUSE_EXCHANGE_AND_REDUCE_LOAD',
      exchange: 'OKX',
      pauseExchange: true,
    })
  })

  it('reads the suspects; over an empty window the NaN average and the 1970 time are unknown', () => {
    const empty = suspectFrom(dataOf('dq/suspect.empty'))
    expect(empty).toEqual({ total: 0, maxSigma: undefined, sources: [], rows: [] })
    const found = suspectFrom(dataOf('dq/suspect.ok'))
    expect(found.sources).toEqual([{ source: 'Bybit', count: 2, maxSigma: 5.6 }])
    expect(found.rows[0]).toMatchObject({ key: 'sus-2', sigma: 5.6, at: Date.parse('2026-10-27T08:02:00Z') })
    expect(() => suspectFrom({ summary: {}, bySource: [], items: [1] })).toThrow(TypeError)
    expect(suspectParams({ symbol: 'BTC-USDT', source: 'Bybit' })).toEqual({
      recentHours: '24',
      limit: '120',
      minSigma: '3',
      symbol: 'BTC-USDT',
      source: 'Bybit',
    })
  })
})

describe('dq · pushes', () => {
  it('reads a pushed row by its camelCase fields; a camelCase 0 wins over a snake_case value [E-Q7-41]', () => {
    const row = pushed({ eventTime: 0, event_time: 9, dqScore: 0, dq_score: 0.9, latencyMs: 0, latency_ms: 5 })
    expect(row).toMatchObject({ eventTime: undefined, dqScore: 0, latencyMs: 0, live: true })
    expect(rowFromPush({ sourceExchange: 'okx' })).toBeUndefined()
  })

  it('drops a pushed incident without a status or with a broken part, whole [E-Q7-42]', () => {
    expect(incidentPushFrom({ severity: 'HIGH' })).toBeUndefined()
    expect(incidentPushFrom({ status: 'ALERT', remediation: { active: 'false' } })).toBeUndefined()
    expect(incidentPushFrom({ status: 'ALERT', manualOverride: [] })).toBeUndefined()
    expect(incidentPushFrom({ status: 'ALERT', acknowledgement: { active: 1 } })).toBeUndefined()
  })

  it('lays a pushed incident over the read field by field: RECOVERING over STARTING, a part merged [E-Q7-43]', () => {
    const read = withPatch(control(), { incident: { lifecycleStatus: 'STARTING' } })
    const patch = incidentPushFrom({
      type: 'DQ_INCIDENT',
      triggerType: 'SCHEDULED_REFRESH',
      status: 'ALERT',
      lifecycleStatus: 'RECOVERING',
      remediation: { reason: 'latest' },
    })
    if (patch === undefined) throw new TypeError('The push was dropped.')
    const next = withPatch(read, patch)
    expect(next.incident).toMatchObject({
      status: 'ALERT',
      lifecycleStatus: 'RECOVERING',
      operatorActionRequired: true,
    })
    expect(next.remediation).toMatchObject({
      active: false,
      reason: 'latest',
      action: 'NONE',
      scope: 'NONE',
      measures: [],
    })
    expect(next.incident).not.toHaveProperty('type')
  })

  it('keeps pushed rows over read ones, each once, at most 120: first 129, last 10 [E-Q7-44]', () => {
    const read = Array.from({ length: 20 }, (_, i) =>
      rowFromRead({
        std_symbol: 'BTC-USDT',
        exchange: 'binance',
        reason_code: 'LATENCY_SPIKE',
        quarantined_at: at(20 - i),
      }),
    ).filter((row) => row !== undefined)
    let live: QuarantineRow[] = []
    for (let n = 11; n <= 129; n += 1) live = withPushedRow(live, pushed({ quarantinedAt: at(n) }))
    const merged = mergeRows(read, live)
    expect(merged).toHaveLength(120)
    expect(merged[0]?.quarantinedAt).toBe(at(129))
    expect(merged.at(-1)?.quarantinedAt).toBe(at(10))
    expect(new Set(merged.map((row) => row.key)).size).toBe(120)
  })

  it('orders pushed and read rows together by quarantine time, a row without one last', () => {
    const read = [
      rowFromRead({ std_symbol: 'BTC-USDT', exchange: 'binance', reason_code: 'SEQ_GAP', quarantined_at: at(30) }),
      rowFromRead({ std_symbol: 'BTC-USDT', exchange: 'okx', reason_code: 'SEQ_GAP' }),
    ].filter((row) => row !== undefined)
    // Pushed before the push link dropped; the read after it holds a newer row.
    const live = [pushed({ quarantinedAt: at(5) })]
    expect(mergeRows(read, live).map((row) => row.quarantinedAt)).toEqual([at(30), at(5), undefined])
  })

  it('matches a row to the conditions, the exchange in any case', () => {
    const row = pushed()
    expect(matches(row, { symbol: 'BTC-USDT', exchange: 'BINANCE', reasonCode: 'LATENCY_SPIKE' })).toBe(true)
    expect(matches(row, { symbol: 'ETH-USDT', exchange: undefined, reasonCode: undefined })).toBe(false)
    expect(matches(row, { symbol: undefined, exchange: 'okx', reasonCode: undefined })).toBe(false)
    expect(matches(row, { symbol: undefined, exchange: undefined, reasonCode: 'SEQ_GAP' })).toBe(false)
  })
})

describe('dq · conditions and address', () => {
  it('asks for 120 rows and only the conditions that are set [E-Q7-40]', () => {
    expect(requestParams({ symbol: undefined, exchange: undefined, reasonCode: undefined })).toEqual({ limit: '120' })
    expect(requestParams({ symbol: 'BTC-USDT', exchange: undefined, reasonCode: 'SEQ_GAP' })).toEqual({
      limit: '120',
      symbol: 'BTC-USDT',
      reasonCode: 'SEQ_GAP',
    })
  })

  it('reads the address leniently and writes only what differs from the default view', () => {
    const address = dqAddressOf({
      symbol: 'btcusdt',
      exchange: 'OKX',
      reason: 'seq-gap',
      tab: 'timeline',
      source: 'Bybit',
    })
    expect(address).toEqual({
      query: { symbol: 'BTC-USDT', exchange: 'okx', reasonCode: 'SEQ_GAP' },
      tab: 'timeline',
      source: 'Bybit',
    })
    expect(dqAddressOf({ exchange: 'kraken', reason: 'NOPE', tab: 'x', source: '<b>' })).toEqual({
      query: { symbol: undefined, exchange: undefined, reasonCode: undefined },
      tab: 'rows',
      source: undefined,
    })
    expect(dqSearchOf(dqAddressOf({}))).toEqual({
      symbol: undefined,
      exchange: undefined,
      reason: undefined,
      tab: undefined,
      source: undefined,
    })
  })
})

describe('dq · words', () => {
  it('names states and reasons, and leaves what it does not know as written', () => {
    expect(stateText('WATCH')).toBe('观察')
    expect(stateText('ALERT')).toBe('告警')
    expect(stateText('MYSTERY')).toBe('MYSTERY')
    expect(stateText(undefined)).toBe('—')
    expect(reasonName('seq-gap')).toBe('序列缺口')
    expect(reasonName('NEW_CODE')).toBe('NEW_CODE')
  })

  it('puts the backend’s reasons in words', () => {
    expect(reasonText('stable')).toBe('稳定')
    expect(reasonText(undefined, '等待评估')).toBe('等待评估')
    expect(reasonText('sourceHealth=DEGRADED,coverage=0.3077,degradedSymbols=9')).toBe(
      '源健康 退化，覆盖率 30.8%，退化交易对 9 个',
    )
    expect(reasonText('phase=OPEN,status=WATCH,sourceHealth=DEGRADED,ack-pending')).toBe(
      '待处理 / 观察，源健康 退化，等待人工确认',
    )
    expect(reasonText('quarantineBurst=21/20')).toBe('隔离激增 21/20')
    expect(reasonText('topReason=LATENCY_SPIKE:5')).toBe('主要原因 延迟突增（5 次）')
    expect(reasonText('topExchange=binance:3')).toBe('主要交易所 Binance（3 次）')
    expect(reasonText('actionMismatch expected=SUPPRESS_SYMBOLS,observed=NONE')).toBe(
      '处置动作不一致（期望 抑制交易对，实际 无）',
    )
    expect(reasonText('suppressedSymbolStillActive=BTC-USDT')).toBe('被抑制的 BTC-USDT 仍在采集')
    expect(reasonText('somethingNew=1')).toBe('somethingNew=1')
  })

  it('writes the timeline newest first with every audit detail kept [E-Q7-05]', () => {
    const entries = timelineOf(workbenchFrom(dataOf('dq/quarantine.ok')).trails)
    expect(entries.map((entry) => entry.kind)).toEqual([
      'acknowledgement',
      'remediation',
      'manual',
      'lifecycle',
      'lifecycle',
      'lifecycle',
    ])
    const remediation = entries.find((entry) => entry.kind === 'remediation')
    expect(remediation?.title).toBe('处置解除')
    expect(remediation?.lines).toEqual([
      '无 · 全局 / 无',
      '来源：定时刷新',
      '前态：抑制交易对 / Binance → 无 / 全局',
      '恢复原因：人工接管已过期',
      'ops-amy / INC-42',
      '抑制 0 对',
    ])
    const manual = entries.find((entry) => entry.kind === 'manual')
    expect(manual?.title).toBe('自然过期')
    expect(manual?.lines).toContain('ops-amy / INC-42')
    const acknowledgement = entries.find((entry) => entry.kind === 'acknowledgement')
    expect(acknowledgement?.lines).toEqual(['ops-li / INC-43', 'investigating source coverage'])
  })
})

describe('dq · whether someone has to act', () => {
  const now = Date.parse('2026-10-27T08:20:00Z')

  it.each(['UNKNOWN', 'STARTING'])('keeps %s evidence pending even after acknowledgement', (status) => {
    const pending = withPatch(control(), {
      incident: { status, operatorActionRequired: false },
      acknowledgement: { active: true },
      remediation: { active: true, expireAt: now + 60_000 },
    })
    expect(verdictOf(pending, autonomy(), now)).toEqual({ kind: 'evidence-pending' })
    expect(verdictOf(withPatch(pending, { remediation: { active: false } }), autonomy(), now)).toEqual({
      kind: 'unknown',
    })
  })

  it('asks for an acknowledgement while the incident waits for one, and stops asking once acknowledged', () => {
    expect(verdictOf(control(), autonomy(), now)).toEqual({ kind: 'acknowledge' })
    const acknowledged = withPatch(control(), { acknowledgement: { active: true } })
    expect(verdictOf(acknowledged, autonomy(), now)).toEqual({ kind: 'none' })
  })

  it('puts a takeover in force first, then a collector that did not carry out the plan', () => {
    const taken = withPatch(control(), { manualOverride: { active: true, expireAt: now + 42 * 60_000 } })
    expect(verdictOf(taken, autonomy({ status: 'FAIL' }), now)).toEqual({ kind: 'override', minutes: 42 })
    expect(verdictOf(control(), autonomy({ status: 'FAIL' }), now)).toEqual({ kind: 'collector' })
    const remediating = withPatch(control(), {
      incident: { operatorActionRequired: false },
      remediation: { active: true },
    })
    expect(verdictOf(remediating, autonomy(), now)).toEqual({ kind: 'remediation' })
  })

  it('lays a write’s answer over a read', () => {
    const read = { askedAt: now, readSequence: 0, workbench: workbenchFrom(dataOf('dq/quarantine.captured')) }
    const next = withAnswer(read, acknowledgementAnswerFrom(dataOf('dq/acknowledge.ok')))
    expect(next.workbench.control.acknowledgement).toMatchObject({ active: true, operator: 'ops-wang' })
    expect(next.askedAt).toBe(now)
  })
})

/** A takeover draft: pause OKX for an hour, with `fields` changed. */
const draft = (fields: Partial<OverrideDraft> = {}): OverrideDraft => ({
  exchange: 'okx',
  action: 'pause',
  symbols: [],
  holdMinutes: 60,
  note: 'okx feed corrupt',
  ticketId: 'INC-50',
  ...fields,
})

describe('dq · commands', () => {
  it('requires an exchange to pause, pairs to suppress, a reason and a ticket, and 1–360 minutes', () => {
    expect(overrideErrors(draft())).toEqual({})
    expect(overrideErrors(draft({ exchange: undefined, note: ' ', ticketId: '', holdMinutes: 361 }))).toEqual({
      exchange: '整所暂停须选择交易所',
      holdMinutes: '保持时长须为 1–360 分钟的整数',
      note: '请写明原因',
      ticketId: '请填写工单号',
    })
    expect(overrideErrors(draft({ action: 'suppress' }))).toEqual({ symbols: '请至少列出一个要抑制的交易对' })
    expect(overrideErrors(draft({ action: 'shed' }))).toEqual({})
    expect(overrideConsequence(draft({ action: 'shed' }))).toBe('降低各交易所的采集负载。')
    expect(overrideErrors(draft({ holdMinutes: Number.NaN })).holdMinutes).toBe('保持时长须为 1–360 分钟的整数')
  })

  it('holds an acknowledgement for at most 240 minutes, as the backend does, with the ticket optional', () => {
    expect(acknowledgeErrors({ holdMinutes: 240, note: '已接手', ticketId: '' })).toEqual({})
    expect(acknowledgeErrors({ holdMinutes: 241, note: '已接手', ticketId: '' })).toEqual({
      holdMinutes: '保持时长须为 1–240 分钟的整数',
    })
    expect(releaseErrors({ note: '', ticketId: '' })).toEqual({ note: '请写明原因' })
  })

  it('sends no operator (the backend records the signed-in user), the exchange in upper case and the action as two switches', () => {
    expect(overrideBody(draft())).toEqual({
      note: 'okx feed corrupt',
      ticketId: 'INC-50',
      exchange: 'OKX',
      suppressedSymbols: [],
      forceLoadShedding: true,
      pauseExchange: true,
      holdMs: 3_600_000,
    })
    expect(overrideBody(draft({ action: 'suppress', exchange: undefined, symbols: ['BTC-USDT'] }))).toMatchObject({
      exchange: '',
      suppressedSymbols: ['BTC-USDT'],
      forceLoadShedding: false,
      pauseExchange: false,
    })
    expect(releaseBody({ note: ' 恢复 ', ticketId: '' })).toEqual({
      note: '恢复',
      ticketId: '',
    })
    expect(acknowledgeBody({ holdMinutes: 30, note: '已接手', ticketId: 'T-1' })).toEqual({
      note: '已接手',
      ticketId: 'T-1',
      holdMs: 1_800_000,
    })
  })

  it('reads typed pairs in any common form and names those it cannot read', () => {
    expect(symbolsOf('btc-usdt, ETHUSDT，sol/usdt、btc_usdt  ???')).toEqual({
      symbols: ['BTC-USDT', 'ETH-USDT', 'SOL-USDT'],
      unreadable: ['???'],
    })
  })

  it('says what a takeover will do to the collection', () => {
    expect(overrideConsequence(draft())).toBe('采集器将停止采集 OKX 的全部交易对，并降低各交易所的采集负载。')
    expect(overrideConsequence(draft({ action: 'shed', exchange: undefined, symbols: ['BTC-USDT', 'ETH-USDT'] }))).toBe(
      '采集器将停止采集 各交易所 的 BTC-USDT、ETH-USDT；降低各交易所的采集负载。',
    )
  })
})

describe('dq · edge cases', () => {
  const now = Date.parse('2026-10-27T08:20:00Z')

  it('says what it does not know as written, and nothing as a dash', () => {
    expect(exchangeName('kraken')).toBe('kraken')
    expect(triggerText(undefined)).toBe('—')
    expect(triggerText(' ')).toBe('—')
    expect(triggerText('manual_override_applied')).toBe('人工接管')
    expect(triggerText('REPLAY')).toBe('REPLAY')
    expect(reasonMeaning('NEW_CODE')).toBeUndefined()
    expect(stateText(' ')).toBe('—')
  })

  it('colours each part of the control plane by what it says', () => {
    const base = control()
    expect(incidentTone({ ...base.incident, status: 'alert' })).toBe('critical')
    expect(incidentTone({ ...base.incident, status: 'PASS' })).toBe('calm')
    expect(lifecycleTone({ ...base.incident, lifecycleStatus: 'OPEN', operatorActionRequired: false })).toBe('warning')
    expect(lifecycleTone({ ...base.incident, lifecycleStatus: 'CLOSED' })).toBe('calm')
    expect(remediationTone({ ...base.remediation, active: true, forceLoadShedding: true })).toBe('critical')
    expect(remediationTone({ ...base.remediation, active: true, forceLoadShedding: false })).toBe('warning')
    expect(overrideTone({ ...base.manualOverride, active: true, pauseExchange: true })).toBe('critical')
    expect(overrideTone({ ...base.manualOverride, active: true, pauseExchange: false })).toBe('warning')
    expect(autonomyTone(autonomy({ status: 'FAIL' }))).toBe('critical')
    expect(autonomyTone(autonomy({ status: 'PENDING', remediationActive: true }))).toBe('warning')
    expect(autonomyTone(autonomy({ status: 'PASS', remediationActive: true }))).toBe('calm')
  })

  it('counts minutes left only while something holds, and knows when it knows nothing', () => {
    expect(minutesLeft(undefined, now)).toBeUndefined()
    expect(minutesLeft(now - 1, now)).toBeUndefined()
    expect(minutesLeft(now + 1, now)).toBe(1)
    const taken = withPatch(control(), { manualOverride: { active: true, expireAt: undefined } })
    expect(verdictOf(taken, undefined, now)).toEqual({ kind: 'override', minutes: undefined })
    const blank = control()
    const unknown = { ...blank, incident: { ...blank.incident, status: undefined, operatorActionRequired: false } }
    expect(verdictOf(unknown, undefined, now)).toEqual({ kind: 'unknown' })
  })

  it('reads a row with only its pair, and a numeric trade id as text', () => {
    const row = rowFromRead({ std_symbol: 'BTC-USDT', trade_id: 77 })
    expect(row).toMatchObject({ key: 'BTC-USDT:::', exchange: undefined, reasonCode: undefined, tradeId: '77' })
    expect(rowFromRead({ std_symbol: 'BTC-USDT', trade_id: 'abc-1' })?.tradeId).toBe('abc-1')
    if (row === undefined) throw new TypeError('The row was not read.')
    expect(matches(row, { symbol: undefined, exchange: 'binance', reasonCode: undefined })).toBe(false)
    expect(requestParams({ symbol: undefined, exchange: 'okx', reasonCode: undefined })).toEqual({
      limit: '120',
      exchange: 'okx',
    })
  })

  it('puts every kind of reason clause in words, keeping what it cannot read', () => {
    expect(reasonText('')).toBe('—')
    expect(reasonText('not-acknowledged,not-configured,loadSheddingNotActive')).toBe('未确认，未配置，降载未生效')
    expect(reasonText('coverage=abc')).toBe('coverage=abc')
    expect(reasonText('coverage=')).toBe('coverage=')
    expect(reasonText('quarantineWarning=7/5')).toBe('隔离预警 7/5')
    expect(reasonText('topReason=LATENCY_SPIKE')).toBe('topReason=LATENCY_SPIKE')
    expect(reasonText('topExchange=okx')).toBe('topExchange=okx')
    expect(reasonText('primaryEvidence=unavailable,errorType=IllegalStateException')).toBe(
      '隔离明细暂不可读，错误类型 IllegalStateException',
    )
    expect(reasonText('primaryEvidence=stale')).toBe('primaryEvidence=stale')
    expect(reasonText('=x,plain')).toBe('=x，plain')
    expect(reasonText('activeMismatch expected=true,observed=false')).toBe('处置开关不一致（期望 true，实际 false）')
    expect(reasonText('exchangeMismatch expected=,observed=OKX')).toBe('目标交易所不一致（期望 全局，实际 OKX）')
    expect(reasonText('exchangeStillActive activeSymbols=[BTC-USDT]')).toBe('交易所仍在采集：[BTC-USDT]')
    expect(reasonText('actionMismatch')).toBe('actionMismatch')
    expect(reasonText('somethingElse a=1')).toBe('somethingElse a=1')
    expect(reasonText('phase=OPEN')).toBe('待处理 / —')
  })

  it('reads suspects with missing names and keys, and grades a deviation', () => {
    const snapshot = suspectFrom({
      summary: { total_events: 1, max_deviation_sigma: 3.1, latest_event_at: '1970-01-01T00:00:00' },
      bySource: [{ event_count: 1 }],
      items: [{ symbol: 'BTC-USDT', event_time: '1970-01-01T00:00:00' }, {}],
    })
    expect(snapshot.maxSigma).toBe(3.1)
    expect(snapshot.sources).toEqual([])
    expect(snapshot.rows.map((row) => row.key)).toEqual(['BTC-USDT::0', '::1'])
    expect(snapshot.rows[0]?.at).toBeUndefined()
    expect(() => suspectFrom({ summary: [], bySource: [], items: [] })).toThrow(TypeError)
    expect(sigmaTone(undefined)).toBe('plain')
    expect(sigmaTone(2.9)).toBe('plain')
    expect(sigmaTone(3)).toBe('notable')
    expect(sigmaTone(5)).toBe('high')
  })

  it('writes audit entries that leave fields out, and puts those without a time last', () => {
    const entries = timelineOf({
      lifecycle: [{}],
      remediation: [{ pauseExchange: true, exchange: 'OKX', updatedAt: now }],
      manual: [{ note: 'stable' }],
      acknowledgement: [{ changeType: 'REOPENED' }],
    })
    expect(entries[0]).toMatchObject({
      kind: 'remediation',
      title: '处置更新',
      lines: ['— · OKX / 无', '来源：—', '整所暂停'],
    })
    expect(entries.slice(1).map((entry) => entry.kind)).toEqual(['lifecycle', 'manual', 'acknowledgement'])
    expect(entries[1]).toMatchObject({ title: '—', lines: ['事件状态：—', '— → —', '稳定', '来源：—'] })
    expect(entries[2]).toMatchObject({ title: 'MANUAL', lines: ['— · 全局', 'manual / no-ticket', '稳定'] })
    expect(entries[3]).toMatchObject({ title: 'REOPENED', lines: ['ops / no-ticket', '—'] })
  })

  it('leaves out top reasons without a code, and reads every part a pushed incident carries', () => {
    const workbench = workbenchFrom({
      ...dataOf('dq/quarantine.captured'),
      topReasons: [{ rejected_count: 3 }, { reason_code: 'seq-gap' }],
    })
    expect(workbench.topReasons).toEqual([{ code: 'SEQ_GAP', count: undefined, symbols: undefined }])
    const patch = incidentPushFrom({
      status: 'WATCH',
      manualOverride: { active: true, operator: 'ops-amy' },
      acknowledgement: { active: false },
    })
    expect(patch?.manualOverride).toMatchObject({ active: true, operator: 'ops-amy' })
    expect(patch?.acknowledgement).toMatchObject({ active: false })
    expect(incidentPushFrom('ALERT')).toBeUndefined()
  })

  it('limits a reason and a ticket in length', () => {
    expect(releaseErrors({ note: '因'.repeat(201), ticketId: 'T'.repeat(65) })).toEqual({
      note: '原因不超过 200 个字',
      ticketId: '工单号不超过 64 个字符',
    })
  })
})

describe('dq · audit entries with partial details', () => {
  it('writes a remediation change whose earlier state names only a scope, expired without an operator', () => {
    const [entry] = timelineOf({
      lifecycle: [],
      remediation: [
        {
          changeType: 'ACTIVATED',
          previousScope: 'NONE',
          action: 'SUPPRESS_SYMBOLS',
          scope: 'SYMBOL',
          suppressedSymbols: ['BTC-USDT', 'ETH-USDT'],
          manualOverrideExpired: true,
          auditAt: Date.parse('2026-10-27T08:00:00Z'),
        },
      ],
      manual: [],
      acknowledgement: [],
    })
    expect(entry).toMatchObject({ title: '处置启动', at: Date.parse('2026-10-27T08:00:00Z') })
    expect(entry?.lines).toEqual([
      '抑制交易对 · 全局 / 按交易对',
      '来源：—',
      '前态：无 / 全局 → 抑制交易对 / 全局',
      '恢复原因：人工接管已过期',
      'manual / no-ticket',
      '抑制 2 对',
    ])
  })

  it('writes a manual change and an acknowledgement with everything they carry', () => {
    const entries = timelineOf({
      lifecycle: [],
      remediation: [],
      manual: [
        {
          changeType: 'MANUAL_APPLIED',
          action: 'PAUSE_EXCHANGE_AND_REDUCE_LOAD',
          exchange: 'OKX',
          operator: 'ops-wang',
          ticketId: 'INC-50',
          updatedAt: 2_000,
        },
      ],
      acknowledgement: [{ operator: 'ops-li', incidentReason: 'quarantineWarning=7/5', updatedAt: 1_000 }],
    })
    expect(entries[0]).toMatchObject({ title: '接管生效', lines: ['暂停并降载 · OKX', 'ops-wang / INC-50'] })
    expect(entries[1]).toMatchObject({ title: '已确认', lines: ['ops-li / no-ticket', '隔离预警 7/5'] })
  })
})
