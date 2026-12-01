import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'

import {
  alertRecordOf,
  alertRecordPageOf,
  batchOutcomeOf,
  confirmedOf,
  overviewOf,
  purgedOf,
  retryOutcomeOf,
  ruleOf,
} from '@/domains/alerts/api/dto'
import {
  acknowledgeAlert,
  acknowledgeAlerts,
  fetchAlertRecords,
  fetchLifecycleCounts,
  markNotificationRead,
  purgeExpiredAlerts,
  removeAlert,
  removeAlerts,
  resolveAlerts,
  saveNotificationRule,
} from '@/domains/alerts/api/workspace-api'
import { batchText } from '@/domains/alerts/model/batch'
import { briefOf, briefPushOf } from '@/domains/alerts/model/brief'
import { factsOf } from '@/domains/alerts/model/facts'
import { routingHealthText, routingStateOf } from '@/domains/alerts/model/notification'
import { alertQueryOf, alertSearchOf, conditionParams, pageParams } from '@/domains/alerts/model/query'
import { isAlertNamed, missingEvidenceText, priceDigits, sourceText } from '@/domains/alerts/model/record'
import { ApiError, createHttpClient } from '@/shared/lib/http'
import { createSession } from '@/shared/lib/session'
import { sample, type SampleName } from '@test/fixtures/samples'
import { answerTotal } from '@test/msw/alert-totals'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'

function client() {
  return createHttpClient({ session: createSession({ refresh: async () => null, channel: null, locks: null }) })
}

function dataOf(name: SampleName): unknown {
  const { body } = sample(name)
  return typeof body === 'object' && body !== null && 'data' in body ? body.data : body
}

const NOW = Date.parse('2026-10-21T04:00:00Z')
const signal = (): AbortSignal => new AbortController().signal

describe('the alert query in the address', () => {
  it('opens on the open alerts, newest first, 20 a page, and reads only what it understands', () => {
    expect(alertQueryOf({})).toEqual({
      status: 'open',
      symbol: undefined,
      type: undefined,
      severity: undefined,
      read: undefined,
      since: undefined,
      sort: 'trigger_time.desc',
      page: 1,
      size: 20,
    })
    expect(
      alertQueryOf({
        status: 'resolved',
        symbol: 'solusdt',
        type: 'WHALE_TRADE',
        severity: 'high',
        read: 'unread',
        since: '24h',
        sort: 'severity.desc',
        page: '3',
        size: '100',
      }),
    ).toEqual({
      status: 'resolved',
      symbol: 'SOL-USDT',
      type: 'WHALE_TRADE',
      severity: 'high',
      read: 'unread',
      since: '24h',
      sort: 'severity.desc',
      page: 3,
      size: 100,
    })
    expect(
      alertQueryOf({ status: 'gone', type: 'PRICE_ALERT', severity: 'urgent', page: '-2', size: '200', sort: 'x' }),
    ).toMatchObject({
      status: 'open',
      type: undefined,
      severity: undefined,
      page: 1,
      size: 20,
      sort: 'trigger_time.desc',
    })
  })

  it('writes only what differs from the default, so the plain address is the default list', () => {
    expect(alertSearchOf(alertQueryOf({}))).toEqual({
      status: undefined,
      symbol: undefined,
      type: undefined,
      severity: undefined,
      read: undefined,
      since: undefined,
      sort: undefined,
      page: undefined,
      size: undefined,
    })
    expect(alertSearchOf(alertQueryOf({ status: 'all', page: '2', size: '50' }))).toMatchObject({
      status: 'all',
      page: '2',
      size: '50',
    })
  })

  it('asks the backend with its own parameter names, the time window in UTC', () => {
    const query = alertQueryOf({
      symbol: 'BTC-USDT',
      severity: 'critical',
      read: 'read',
      since: '1h',
      sort: 'trigger_time.asc',
    })
    expect(pageParams(query, NOW)).toEqual({
      current: '1',
      size: '20',
      lifecycleStatus: 'OPEN',
      symbol: 'BTC-USDT',
      severity: 'CRITICAL',
      isRead: 'true',
      startTime: '2026-10-21T03:00:00',
      orderBy: 'trigger_time',
      orderDirection: 'asc',
    })
    expect(conditionParams(alertQueryOf({ status: 'all' }), NOW)).toEqual({})
    expect(conditionParams(query, NOW, 'resolved')).toMatchObject({ lifecycleStatus: 'RESOLVED' })
  })
})

describe('alert records', () => {
  it('keeps the record id and the business id apart, and leaves what is missing absent', () => {
    const record = alertRecordOf(dataOf('alerts/detail.whale'))
    expect(record).toMatchObject({
      recordId: 4,
      alertId: 'alert-1792480646268-22514184',
      type: 'WHALE_TRADE',
      severity: 'critical',
      lifecycle: 'open',
      unread: true,
      dedupCount: 40,
      sourceExchange: 'kline-1m',
      dqScore: undefined,
      brief: undefined,
      triggeredAt: Date.parse('2026-10-21T03:35:26.522Z'),
    })
    expect(alertRecordOf({ id: 9 })).toMatchObject({
      alertId: '9',
      lifecycle: 'open',
      price: undefined,
      changePercent: undefined,
      dedupCount: 1,
      message: '',
    })
    expect(isAlertNamed(alertRecordOf({ id: 9 }), '9')).toBe(true)
    expect(isAlertNamed(record, 'alert-1792480646268-22514184')).toBe(true)
    expect(isAlertNamed(record, '5')).toBe(false)
  })

  it('reads the brief by either spelling, keeping provenance warnings and unknown rates unknown', () => {
    const record = alertRecordOf(dataOf('alerts/detail.with-brief'))
    expect(record.brief).toEqual({
      summary: 'SOL 5 分钟上涨 3.42%，同期成交额放大。',
      recommendation: '观察 30 分钟内是否回落，勿据此下单。',
      advisoryOnly: true,
      grounded: true,
      dataMissingReason: undefined,
      hitRate: { winRate: 0.61, sampleCount: 100, avgReturn30m: 0.008 },
      hitRateStatus: 'AVAILABLE',
      evidence: [
        {
          nodeId: 'brief:alert-1792491908099-27847aba:0:query_kline',
          toolName: 'query_kline',
          source: 'canonical-kline',
          observedAt: 1_792_491_900_000,
          provenance: 'OBSERVED',
          originalProvenance: undefined,
          normalized: false,
        },
        {
          nodeId: 'brief:alert-1792491908099-27847aba:1:java-alert-brief',
          toolName: 'alert_brief_service',
          source: 'java-api',
          observedAt: undefined,
          provenance: 'UNKNOWN',
          originalProvenance: 'MODELLED',
          normalized: true,
        },
      ],
    })
    expect(record.explanation).toBe('**价格驱动**：成交额放大【短时】。')
    const snake = briefPushOf({
      alertId: 15,
      summary: 's',
      grounded: false,
      data_missing_reason: 'project_evidence_timeout',
      historical_hit_rate: { win_rate: 0.5, sample_count: 3 },
      historical_hit_rate_status: 'AVAILABLE',
      evidence_refs: [{ node_id: 'n-1', tool_name: 't', provenance: 'synthetic' }, { tool_name: 'no id' }],
    })
    expect(snake).toMatchObject({
      alertId: '15',
      brief: {
        grounded: false,
        dataMissingReason: 'project_evidence_timeout',
        hitRate: undefined,
        hitRateStatus: 'UNAVAILABLE',
        evidence: [{ nodeId: 'n-1', toolName: 't', provenance: 'SYNTHETIC' }],
      },
    })
    expect(briefPushOf({ summary: 'no alert' })).toBeUndefined()
  })

  it('refuses a page whose records are not a list, whose total is not a count, or whose rows have no id [C-A7-15]', () => {
    expect(alertRecordPageOf(dataOf('alerts/page.open'))).toMatchObject({
      total: 3,
      records: [{ recordId: 4 }, { recordId: 12 }, { recordId: 7 }],
    })
    expect(() => alertRecordPageOf({ total: 1, records: {} })).toThrow(TypeError)
    expect(() => alertRecordPageOf({ total: -1, records: [] })).toThrow(TypeError)
    expect(() => alertRecordPageOf({ total: 1, records: [{ alertId: 'a' }] })).toThrow(TypeError)
  })

  it('lists the readings of each type, never making up a missing one', () => {
    expect(factsOf(alertRecordOf(dataOf('alerts/detail.with-brief')))).toEqual([
      { label: '变动幅度', value: '+3.42%' },
      { label: '触发阈值', value: '3.00%' },
      { label: '检测窗口', value: '5 分钟' },
      { label: '变动前价格', value: '106.17' },
    ])
    expect(
      factsOf(
        alertRecordOf({
          id: 1,
          alertType: 'ARBITRAGE_OPPORTUNITY',
          metadata: {
            minExchange: 'okx',
            minPrice: 100,
            maxExchange: 'binance',
            maxPrice: 100.8,
            spreadPct: 0.8,
            durationMs: 1500,
          },
        }),
      ),
    ).toEqual([
      { label: '低价所', value: 'okx @ 100.00' },
      { label: '高价所', value: 'binance @ 100.80' },
      { label: '价差', value: '+0.80%', notable: true },
      { label: '持续时间', value: '1.5 秒' },
    ])
    expect(
      factsOf(
        alertRecordOf({ id: 1, alertType: 'VOLUME_ANOMALY', metadata: { currentVolume: 300, volumeMultiplier: 3 } }),
      ),
    ).toEqual([
      { label: '当前成交量', value: '300.00' },
      { label: '放大倍数', value: '3.0×' },
    ])
    expect(
      factsOf(
        alertRecordOf({
          id: 1,
          alertType: 'WHALE_TRADE',
          metadata: { tradeAmount: '106876.56', tradeDirection: 'sell', tradeCount: 3 },
        }),
      ),
    ).toEqual([
      { label: '交易金额', value: '106,876.56' },
      { label: '方向', value: '卖出' },
      { label: '笔数', value: '3' },
    ])
    expect(
      factsOf(
        alertRecordOf({
          id: 1,
          alertType: 'RSI_OVERBOUGHT',
          metadata: { score: 32, marketScope: 'COMPOSITE_TRADES', live: true, brief: {}, nested: {} },
        }),
      ),
    ).toEqual([
      { label: 'score', value: '32' },
      { label: 'marketScope', value: 'COMPOSITE_TRADES' },
      { label: 'live', value: '是' },
    ])
  })

  it('shows prices with the digits their size needs, and names sources in words', () => {
    expect([
      priceDigits(82_866.01),
      priceDigits(106.16),
      priceDigits(1.5),
      priceDigits(0.5),
      priceDigits(0.000123),
    ]).toEqual([2, 2, 4, 5, 8])
    expect([
      sourceText('composite'),
      sourceText('okx'),
      sourceText(undefined),
      sourceText('unknown'),
      sourceText('kline-1m'),
    ]).toEqual(['跨交易所复合市场', 'OKX', '来源未知', '来源未知', 'kline-1m'])
  })
})

describe('the workspace API', () => {
  it('reads a page and the three lifecycle totals under the same conditions [C-A7-42]', async () => {
    const asked: string[] = []
    server.use(
      http.get('/api/alerts', ({ request }) => {
        asked.push(new URL(request.url).search)
        return new URL(request.url).searchParams.get('size') === '1'
          ? answerTotal(request)
          : respondWith('alerts/page.open')
      }),
    )
    const query = alertQueryOf({ symbol: 'BTC-USDT' })

    await fetchAlertRecords(client(), query, NOW, signal())
    await expect(fetchLifecycleCounts(client(), query, NOW, signal())).resolves.toEqual({
      open: 9,
      acked: 14,
      resolved: 14,
    })

    expect(asked[0]).toBe(
      '?current=1&size=20&lifecycleStatus=OPEN&symbol=BTC-USDT&orderBy=trigger_time&orderDirection=desc',
    )
    expect(asked.slice(1).toSorted()).toEqual(
      [
        '?current=1&size=1&lifecycleStatus=OPEN&symbol=BTC-USDT',
        '?current=1&size=1&lifecycleStatus=ACKED&symbol=BTC-USDT',
        '?current=1&size=1&lifecycleStatus=RESOLVED&symbol=BTC-USDT',
      ].toSorted(),
    )
  })

  it('addresses actions by the record id, with the batch ids as the body [C-A7-42]', async () => {
    const sent: string[] = []
    const record = async ({ request }: { request: Request }) => {
      const body = request.method === 'PUT' || request.method === 'DELETE' ? await request.text() : ''
      sent.push(`${request.method} ${new URL(request.url).pathname}${new URL(request.url).search} ${body}`)
      if (new URL(request.url).pathname.endsWith('/expired'))
        return HttpResponse.json({ code: 200, data: { deleted: 3, keepDays: 30 } })
      if (body.startsWith('[')) return HttpResponse.json({ code: 200, data: { total: 2, success: 2 } })
      return HttpResponse.json({ code: 200, message: 'ok', data: null })
    }
    server.use(http.put('/api/alerts/*', record), http.delete('/api/alerts/*', record))
    const api = client()

    await acknowledgeAlert(api, 4)
    await removeAlert(api, 4)
    await acknowledgeAlerts(api, [4, 7])
    await removeAlerts(api, [4, 7])
    await expect(purgeExpiredAlerts(api)).resolves.toBe(3)

    expect(sent).toEqual([
      'PUT /api/alerts/4/read ',
      'DELETE /api/alerts/4 ',
      'PUT /api/alerts/batch-read [4,7]',
      'DELETE /api/alerts/batch [4,7]',
      'DELETE /api/alerts/expired?days=30 ',
    ])
  })

  it('accepts a write answered with an empty 204, and refuses one answered with 500, keeping the backend’s message [C-A7-43] [C-A7-44]', async () => {
    server.use(
      http.put('/api/alerts/4/read', () => new HttpResponse(null, { status: 204 })),
      http.put('/api/alerts/5/read', () => HttpResponse.json({ code: 500, message: '数据库不可用' }, { status: 500 })),
    )
    await expect(acknowledgeAlert(client(), 4)).resolves.toBeUndefined()
    await expect(acknowledgeAlert(client(), 5)).rejects.toMatchObject({ kind: 'server', serverMessage: '数据库不可用' })
  })

  it('rejects reads and writes refused with 401 or 403, carrying the status [C-A7-45]', async () => {
    server.use(
      http.get('/api/alerts', () => HttpResponse.json({ code: 403, message: 'Forbidden' }, { status: 403 })),
      http.delete('/api/alerts/expired', () => HttpResponse.json({ code: 403, message: 'Forbidden' }, { status: 403 })),
      http.put('/api/alerts/batch-resolve', () =>
        HttpResponse.json({ code: 401, message: 'Unauthorized' }, { status: 401 }),
      ),
    )
    const read = fetchAlertRecords(client(), alertQueryOf({}), NOW, signal())
    await expect(read).rejects.toBeInstanceOf(ApiError)
    await expect(read).rejects.toMatchObject({ status: 403 })
    await expect(purgeExpiredAlerts(client())).rejects.toMatchObject({ kind: 'forbidden', status: 403 })
    // A batch resolve refused as a whole is a failure, not a batch of zero.
    await expect(resolveAlerts(client(), [4])).rejects.toMatchObject({ kind: 'unauthorized', status: 401 })
  })

  it('resolves a batch with the backend’s batch resolve, counting what it resolved [FR-03→M95]', async () => {
    const bodies: unknown[] = []
    server.use(
      http.put('/api/alerts/batch-resolve', async ({ request }) => {
        bodies.push(await request.json())
        return respondWith('alerts/batch-resolved')
      }),
    )
    await expect(resolveAlerts(client(), [1, 2, 999999999])).resolves.toEqual({ requested: 3, succeeded: 2 })
    expect(bodies).toEqual([[1, 2, 999999999]])
  })

  it('splits a selection above 200 into requests of at most 200 [FR-03→M95]', async () => {
    const sizes: number[] = []
    server.use(
      http.put('/api/alerts/batch-resolve', async ({ request }) => {
        const body: unknown = await request.json()
        const ids = Array.isArray(body) ? body : []
        sizes.push(ids.length)
        return HttpResponse.json({ code: 200, data: { total: ids.length, success: ids.length, results: [] } })
      }),
    )
    const ids = Array.from({ length: 450 }, (_, index) => index + 1)
    await expect(resolveAlerts(client(), ids)).resolves.toEqual({ requested: 450, succeeded: 450 })
    expect(sizes).toEqual([200, 200, 50])
  })

  it('trusts a batch report only when it covers what was asked [C-A7-08]', () => {
    expect(batchOutcomeOf(2)({ total: 2, success: 1 })).toEqual({ requested: 2, succeeded: 1 })
    expect(() => batchOutcomeOf(2)({ total: 3, success: 1 })).toThrow(TypeError)
    expect(() => batchOutcomeOf(2)({ total: 2, success: 3 })).toThrow(TypeError)
    expect(() => batchOutcomeOf(2)({ total: 2, success: 1.5 })).toThrow(TypeError)
    expect(purgedOf({ deleted: 0 })).toBe(0)
    expect(() => purgedOf({ deleted: -1 })).toThrow(TypeError)
  })

  it('sends a routing rule as the backend names its fields, and marks a delivery read only on a confirmed null', async () => {
    let posted: unknown
    server.use(
      http.post('/api/alerts/notifications/rules', async ({ request }) => {
        posted = await request.json()
        return respondWith('alerts/notifications.rule.saved')
      }),
      http.put('/api/alerts/notifications/34/read', () => HttpResponse.json({ code: 200, data: null })),
      http.put('/api/alerts/notifications/35/read', () => new HttpResponse(null, { status: 204 })),
    )
    await expect(
      saveNotificationRule(client(), {
        id: undefined,
        name: '高危 Webhook',
        symbolPattern: '*',
        severityMin: 'high',
        channel: 'WEBHOOK',
        enabled: true,
        quietHoursMuted: true,
        maxPerHour: 60,
      }),
    ).resolves.toMatchObject({ id: 3, name: '高危 Webhook', severityMin: 'high' })
    expect(posted).toEqual({
      name: '高危 Webhook',
      symbolPattern: '*',
      severityMin: 'HIGH',
      channel: 'WEBHOOK',
      enabled: true,
      quietHoursMuted: true,
      maxPerHour: 60,
    })
    await expect(markNotificationRead(client(), 34)).resolves.toBeUndefined()
    await expect(markNotificationRead(client(), 35)).rejects.toMatchObject({ kind: 'contract' })
  })
})

describe('notification routing', () => {
  it('reads the overview, translating its zone-less UTC times', () => {
    const overview = overviewOf(dataOf('alerts/notifications.overview'))
    expect(overview.summary).toEqual({
      delivered: 0,
      failed: 0,
      skipped: 17,
      pending: 0,
      unread: 0,
      total: 17,
      retryBacklog: 0,
      deadLettered: undefined,
    })
    expect(overview.quietHours).toEqual({ enabled: true, active: true, startHourUtc: 22, endHourUtc: 7 })
    expect(overview.fatiguedSymbols).toEqual(['SOL-USDT', 'BNB-USDT', 'BTC-USDT', 'ETH-USDT'])
    expect(overview.deliveries[0]).toEqual({
      id: 34,
      symbol: 'SOL-USDT',
      severity: 'high',
      status: 'skipped',
      channel: 'IN_APP_WEBSOCKET',
      reason: 'NO_SUBSCRIBERS',
      createdAt: Date.parse('2026-10-20T10:25:08Z'),
    })
    expect(overview.ruleCount).toBe(0)
  })

  it('reads deliveries given up after the last attempt as such, with their count [C-09→M102]', () => {
    const data = dataOf('alerts/notifications.overview')
    if (typeof data !== 'object' || data === null || !('summary' in data) || !('deliveries' in data))
      throw new TypeError('No overview.')
    const { summary, deliveries } = data
    if (typeof summary !== 'object' || !Array.isArray(deliveries)) throw new TypeError('No summary.')
    const overview = overviewOf({
      ...data,
      summary: { ...summary, recentDeadLettered: 1 },
      deliveries: [
        { ...deliveries[0], deliveryStatus: 'DEAD_LETTER', routingReason: 'MAX_ATTEMPTS_EXHAUSTED:TIMEOUT' },
      ],
    })
    expect(overview.summary.deadLettered).toBe(1)
    expect(overview.deliveries[0]).toMatchObject({ status: 'dead-letter', reason: 'MAX_ATTEMPTS_EXHAUSTED:TIMEOUT' })
  })

  it('treats null, an empty answer, a 204 and a missing summary as no overview [C-A7-24] [A-R7-27]', () => {
    for (const data of [null, undefined, [], { channels: [] }, { summary: [] }]) {
      expect(() => overviewOf(data)).toThrow(TypeError)
    }
  })

  it('accepts a retry outcome only when delivered is at most scanned; none delivered is fine [C-A7-26]', () => {
    expect(retryOutcomeOf({ scanned: 0, delivered: 0 })).toEqual({ scanned: 0, delivered: 0 })
    expect(() => retryOutcomeOf({ scanned: 1, delivered: 2 })).toThrow(TypeError)
    expect(() => retryOutcomeOf(null)).toThrow(TypeError)
    expect(() => confirmedOf(undefined)).toThrow(TypeError)
  })

  it('reads a rule, falling back to the backend’s defaults for what it lacks', () => {
    expect(ruleOf({ id: 1, name: 'r', channel: 'SMS', severityMin: 'LOUD', maxPerHour: 'x' })).toEqual({
      id: 1,
      name: 'r',
      symbolPattern: '*',
      severityMin: 'high',
      channel: 'WEBHOOK',
      enabled: true,
      quietHoursMuted: true,
      maxPerHour: 60,
    })
    expect(() => ruleOf({ name: 'no id' })).toThrow(TypeError)
  })

  it('puts no access first, then a failure (error before any success, snapshot after one), then reading [C-A7-27]', () => {
    expect(routingStateOf({ denied: true, failed: true, hasData: true, loading: false })).toBe('denied')
    expect(routingStateOf({ denied: false, failed: true, hasData: false, loading: false })).toBe('error')
    expect(routingStateOf({ denied: false, failed: true, hasData: true, loading: true })).toBe('degraded')
    expect(routingStateOf({ denied: false, failed: false, hasData: false, loading: true })).toBe('loading')
    expect(routingStateOf({ denied: false, failed: false, hasData: true, loading: false })).toBe('ready')
    const summary = {
      delivered: 1,
      failed: 0,
      skipped: 0,
      pending: 0,
      unread: 0,
      total: 1,
      retryBacklog: 0,
      deadLettered: undefined,
    }
    expect(routingHealthText('ready', summary)).toBe('投递正常')
    expect(routingHealthText('ready', { ...summary, failed: 1 })).toBe('有失败投递')
    expect(routingHealthText('ready', { ...summary, deadLettered: 2 })).toBe('有放弃的投递')
    expect(routingHealthText('ready', { ...summary, delivered: 0, pending: 2 })).toBe('等待发送')
    expect(routingHealthText('ready', { ...summary, delivered: 0 })).toBe('暂无投递')
    expect(routingHealthText('degraded', summary)).toBe('历史快照')
    expect(routingHealthText('ready', undefined)).toBe('暂不可用')
  })
})

/** The readings of a record of `alertType` with `metadata`. */
const facts = (alertType: string, metadata: Record<string, unknown>, extra: Record<string, unknown> = {}) =>
  factsOf(alertRecordOf({ id: 1, alertType, metadata, ...extra }))

describe('alert model · edges', () => {
  it('words a batch outcome by its real count', () => {
    expect(batchText('确认', { requested: 3, succeeded: 3 })).toEqual({ tone: 'ok', text: '确认 3/3 条预警' })
    expect(batchText('删除', { requested: 3, succeeded: 0 })).toEqual({
      tone: 'warning',
      text: '删除 0/3 条预警，部分记录未处理，请刷新确认',
    })
  })

  it('reads a brief’s moments from epoch or ISO text, and drops what it cannot read', () => {
    expect(briefOf('brief')).toBeUndefined()
    expect(
      briefOf({
        isAdvisoryOnly: false,
        historicalHitRate: 'n/a',
        evidenceRefs: 'none',
      }),
    ).toEqual({
      summary: undefined,
      recommendation: undefined,
      advisoryOnly: false,
      grounded: undefined,
      dataMissingReason: undefined,
      hitRate: undefined,
      hitRateStatus: 'UNKNOWN',
      evidence: [],
    })
    const refs = briefOf({
      evidenceRefs: [
        { nodeId: 'a', observedAt: '2026-10-21T03:00:00Z' },
        { nodeId: 'b', observedAt: 'later' },
        { nodeId: 'c', observedAt: Number.NaN },
        { nodeId: 'd', observed_at: 1_792_491_900_000 },
        'not an object',
      ],
      historicalHitRate: { winRate: 0.5, sampleCount: -1 },
    })
    expect(refs?.evidence.map((ref) => ref.observedAt)).toEqual([
      Date.parse('2026-10-21T03:00:00Z'),
      undefined,
      undefined,
      1_792_491_900_000,
    ])
    expect(refs?.evidence.map((ref) => ref.provenance)).toEqual(['DERIVED', 'DERIVED', 'DERIVED', 'DERIVED'])
    expect(refs?.hitRate).toBeUndefined()
    expect(refs?.hitRateStatus).toBe('UNKNOWN')
    expect(briefPushOf('push')).toBeUndefined()
    expect(briefPushOf({ alertId: '  ' })).toBeUndefined()
  })

  it('retains a measured zero in qualified historical statistics', () => {
    const brief = briefOf({
      historicalHitRateStatus: 'AVAILABLE',
      historicalHitRate: { sampleCount: 2, winRate: 0, avgReturn30m: 0 },
    })
    expect(brief?.hitRateStatus).toBe('AVAILABLE')
    expect(brief?.hitRate).toEqual({ sampleCount: 2, winRate: 0, avgReturn30m: 0 })
  })

  it.each([
    { status: 'AVAILABLE', rate: { sampleCount: 2, winRate: -0.1, avgReturn30m: 0 }, expected: 'UNAVAILABLE' },
    { status: 'AVAILABLE', rate: { sampleCount: 2, winRate: 1.1, avgReturn30m: 0 }, expected: 'UNAVAILABLE' },
    { status: 'AVAILABLE', rate: { sampleCount: 0, winRate: 0, avgReturn30m: 0 }, expected: 'UNAVAILABLE' },
    { status: 'AVAILABLE', rate: { sampleCount: -1, winRate: 0, avgReturn30m: 0 }, expected: 'UNAVAILABLE' },
    { status: 'AVAILABLE', rate: { sampleCount: 2.5, winRate: 0, avgReturn30m: 0 }, expected: 'UNAVAILABLE' },
    { status: 'AVAILABLE', rate: { sampleCount: '2', winRate: 0, avgReturn30m: 0 }, expected: 'UNAVAILABLE' },
    { status: 'AVAILABLE', rate: { sampleCount: 2, avgReturn30m: 0 }, expected: 'UNAVAILABLE' },
    { status: 'AVAILABLE', rate: { sampleCount: 2, winRate: 0, avgReturn30m: Number.NaN }, expected: 'UNAVAILABLE' },
    { status: 'AVAILABLE', rate: null, expected: 'UNAVAILABLE' },
    { status: 'EMPTY', rate: null, expected: 'EMPTY' },
    { status: 'EMPTY', rate: {}, expected: 'UNAVAILABLE' },
    { status: 'NOT_APPLICABLE', rate: undefined, expected: 'NOT_APPLICABLE' },
    { status: 'NOT_APPLICABLE', rate: {}, expected: 'UNAVAILABLE' },
    { status: 'UNAVAILABLE', rate: null, expected: 'UNAVAILABLE' },
    { status: 'UNRECOGNIZED', rate: {}, expected: 'UNKNOWN' },
  ])('keeps historical statistics qualified: $status → $expected', ({ status, rate, expected }) => {
    const brief = briefOf({ historicalHitRateStatus: status, historicalHitRate: rate })
    expect(brief?.hitRateStatus).toBe(expected)
    expect(brief?.hitRate).toBeUndefined()
  })

  it('lists only the readings a type actually carries', () => {
    expect(facts('PRICE_DROP', {})).toEqual([])
    expect(facts('PRICE_DROP', { changePercent: '-2.5', threshold: '', windowMinutes: 'soon' })).toEqual([
      { label: '变动幅度', value: '−2.50%' },
    ])
    expect(facts('ARBITRAGE_OPPORTUNITY', { minPrice: 1.5, maxExchange: 'bybit' }, { changePercent: 0.2 })).toEqual([
      { label: '低价所', value: '来源未知 @ 1.5000' },
      { label: '高价所', value: 'bybit' },
      { label: '价差', value: '+0.20%', notable: false },
    ])
    expect(facts('ARBITRAGE_OPPORTUNITY', {})).toEqual([])
    expect(facts('WHALE_TRADE', { tradeDirection: 'buy' })).toEqual([{ label: '方向', value: '买入' }])
    expect(facts('VOLUME_ANOMALY', { avgVolume: 12, statisticsWindowMinutes: 15 })).toEqual([
      { label: '均值', value: '12.00' },
      { label: '统计窗口', value: '15 分钟' },
    ])
    expect(facts('MOMENTUM_SHIFT', { flag: false, empty: '', ratio: Number.POSITIVE_INFINITY })).toEqual([
      { label: 'flag', value: '否' },
    ])
  })

  it('shows CEP window evidence as exact fractions and never substitutes the last bar change', () => {
    const condition = {
      stepIndex: 0,
      patternName: 'rise',
      matchedAtMs: 300_000,
      conditionType: 'PRICE_SPIKE',
      operator: 'GREATER_THAN',
      threshold: '1.000000000000000001',
      observationWindowMinutes: 5,
      numerator: '200',
      denominator: '100',
      startTimeMs: 0,
      endTimeMs: 300_000,
    }
    const metadata = { schemaVersion: 2, matchedConditions: [condition] }
    expect(facts('CEP_RULE_MATCH', metadata, { changePercent: 0.3937 })).toEqual([
      { label: '步骤 1 · 条件 1', value: '累计涨幅；(200 ÷ 100)%；阈值 > 1.000000000000000001%；观察 5 分钟' },
      { label: '条件 1 · 范围（UTC）', value: '1970-01-01T00:00:00.000Z 至 1970-01-01T00:05:00.000Z（结束不含）' },
    ])
    const price = {
      ...condition,
      stepIndex: 1,
      conditionType: 'PRICE_BELOW',
      operator: 'LESS_THAN_OR_EQUAL',
      observationWindowMinutes: undefined,
      threshold: '101',
      numerator: '100',
      denominator: '1',
    }
    expect(facts('CEP_RULE_MATCH', { schemaVersion: 2, matchedConditions: [condition, price] })).toHaveLength(4)
    expect(facts('CEP_RULE_MATCH', { schemaVersion: 2, matchedConditions: [price] })[0]).toEqual({
      label: '步骤 2 · 条件 1',
      value: '收盘价；(100 ÷ 1)；阈值 ≤ 101',
    })
    expect(
      facts('CEP_RULE_MATCH', { schemaVersion: 2, matchedConditions: [{ ...price, observationWindowMinutes: null }] }),
    ).toHaveLength(2)
    expect(
      facts('CEP_RULE_MATCH', {
        schemaVersion: 2,
        matchedConditions: [{ ...condition, conditionType: 'VOLUME_ANOMALY', operator: 'GREATER_THAN_OR_EQUAL' }],
      })[0],
    ).toEqual({
      label: '步骤 1 · 条件 1',
      value: '相邻等长窗成交量倍数；(200 ÷ 100) 倍；阈值 ≥ 1.000000000000000001 倍；观察 5 分钟',
    })
    for (const damaged of [
      { schemaVersion: 1, matchedConditions: [condition] },
      {},
      { schemaVersion: 2, matchedConditions: [] },
      { schemaVersion: 2, matchedConditions: 'missing' },
      ...[
        null,
        [],
        { ...condition, conditionType: 'OTHER' },
        { ...condition, conditionType: 'constructor' },
        { ...condition, conditionType: null },
        { ...condition, operator: 'OTHER' },
        { ...condition, operator: 'toString' },
        { ...condition, operator: null },
        { ...condition, stepIndex: '0' },
        { ...condition, stepIndex: -1 },
        { ...condition, stepIndex: 0.1 },
        { ...condition, threshold: 1 },
        { ...condition, numerator: 'NaN' },
        { ...condition, denominator: '0' },
        { ...condition, denominator: '-1' },
        { ...condition, denominator: 'x' },
        { ...condition, startTimeMs: '0' },
        { ...condition, startTimeMs: 0.1 },
        { ...condition, endTimeMs: 9e15 },
        { ...condition, endTimeMs: 0 },
        { ...condition, matchedAtMs: 1 },
        { ...condition, observationWindowMinutes: '5' },
        { ...condition, observationWindowMinutes: 0.5 },
        { ...condition, observationWindowMinutes: 0 },
        { ...price, observationWindowMinutes: 5 },
      ].map((value) => ({ schemaVersion: 2, matchedConditions: [condition, value] })),
    ]) {
      expect(facts('CEP_RULE_MATCH', damaged, { changePercent: 0.3937 })).toEqual([
        { label: '命中证据', value: '缺失或无法读取' },
      ])
    }
  })

  it('names missing evidence and sources, and sizes prices at the extremes', () => {
    expect(missingEvidenceText('project_evidence_timeout')).toBe('工具取证超时')
    expect(missingEvidenceText('project_evidence_empty')).toBe('未返回有效证据')
    expect(missingEvidenceText('missing_project_evidence')).toBe('缺少项目证据')
    expect(missingEvidenceText(undefined)).toBe('缺少项目证据')
    expect(sourceText('')).toBe('来源未知')
    expect(sourceText('Bybit')).toBe('Bybit')
    expect(priceDigits(0)).toBe(2)
    expect(priceDigits(-5)).toBe(4)
    expect(priceDigits(65_000)).toBe(2)
  })
})
