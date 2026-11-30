import { describe, expect, it } from 'vitest'

import {
  acknowledgeErrors,
  autonomyTone,
  exchangeName,
  incidentTone,
  lifecycleTone,
  minutesLeft,
  overrideTone,
  reasonMeaning,
  remediationTone,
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

const control = (): DqControl => workbenchFrom(dataOf('dq/quarantine.captured')).control

const autonomy = (fields: Partial<DqAutonomy> = {}): DqAutonomy => ({
  ...autonomyFrom(dataOf('dq/autonomy.captured')),
  ...fields,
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
      remediation: { active: true, reason: 'latest' },
    })
    if (patch === undefined) throw new TypeError('The push was dropped.')
    const next = withPatch(read, patch)
    expect(next.incident).toMatchObject({
      status: 'ALERT',
      lifecycleStatus: 'RECOVERING',
      operatorActionRequired: true,
    })
    expect(next.remediation).toMatchObject({ active: true, reason: 'latest', action: 'NONE', scope: 'NONE' })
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
    const read = { askedAt: now, workbench: workbenchFrom(dataOf('dq/quarantine.captured')) }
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
    expect(overrideConsequence(draft())).toBe('采集器将停止采集 OKX 的全部交易对。')
    expect(overrideConsequence(draft({ action: 'shed', exchange: undefined, symbols: ['BTC-USDT', 'ETH-USDT'] }))).toBe(
      '采集器将停止采集 各交易所 的 BTC-USDT、ETH-USDT，并降低 各交易所 的采集负载。',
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
