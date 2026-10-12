import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import DqQuarantineWorkbench from '@/features/dq/DqQuarantineWorkbenchWorkspace.vue'
import { ElMessage } from 'element-plus'

const analysisApi = vi.hoisted(() => ({
  getDqQuarantine: vi.fn(),
  getDqAutonomyStatus: vi.fn(),
  acknowledgeDqIncident: vi.fn(),
  applyManualDqOverride: vi.fn(),
  releaseManualDqOverride: vi.fn()
}))

const monitorApi = vi.hoisted(() => ({
  getDqSuspectEvents: vi.fn()
}))

const websocketState = vi.hoisted(() => ({
  handlers: new Map(),
  connected: true
}))

vi.mock('@/api/analysis', () => analysisApi)
vi.mock('@/api/monitor', () => monitorApi)
vi.mock('@/utils/websocket', () => ({
  getConnectionStatus: () => websocketState.connected,
  onWebSocketEvent: (event, callback) => {
    websocketState.handlers.set(event, callback)
  },
  offWebSocketEvent: (event) => {
    websocketState.handlers.delete(event)
  }
}))

const makeComponent = (name) => ({
  name,
  template:
    '<div><slot name="header" /><slot name="meta" /><slot name="actions" /><slot /><slot name="prefix" /><slot name="footer" /></div>'
})

const makeStaticComponent = (name) => ({
  name,
  template: '<div></div>'
})

describe('DqQuarantineWorkbench', () => {
  beforeEach(() => {
    analysisApi.getDqQuarantine.mockReset()
    analysisApi.getDqAutonomyStatus.mockReset()
    monitorApi.getDqSuspectEvents.mockReset()
    // 默认给 suspect 一个空成功响应，避免既有用例受未 stub 的新请求影响
    monitorApi.getDqSuspectEvents.mockResolvedValue({
      summary: {},
      bySource: [],
      items: []
    })
    websocketState.handlers.clear()
    websocketState.connected = true
  })

  it('exposes the primary quarantine state at the page boundary', async () => {
    analysisApi.getDqQuarantine.mockResolvedValue({ data: { summary: {} } })
    const wrapper = shallowMount(DqQuarantineWorkbench, {
      global: { stubs: { PageShell: makeComponent('PageShell') } }
    })
    await flushPromises()

    const shell = wrapper.find('[data-state]')
    expect(shell.attributes('data-state')).toBe('empty')
    expect(shell.attributes('aria-busy')).toBe('false')
  })

  it('ignores an obsolete suspect response and keeps the latest loading state', async () => {
    analysisApi.getDqQuarantine.mockResolvedValue({ data: { summary: {} } })
    let resolveOld
    let resolveLatest
    monitorApi.getDqSuspectEvents.mockResolvedValueOnce({ items: [], summary: {}, bySource: [] })
    monitorApi.getDqSuspectEvents
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveOld = resolve
          })
      )
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveLatest = resolve
          })
      )
    const wrapper = shallowMount(DqQuarantineWorkbench, {
      global: { stubs: { PageShell: makeComponent('PageShell') } }
    })
    const oldRequest = wrapper.vm.loadSuspect()
    const latestRequest = wrapper.vm.loadSuspect()
    resolveOld({ items: [{ id: 'old' }], summary: { source: 'old' }, bySource: [] })
    await oldRequest
    expect(wrapper.vm.suspectLoading).toBe(true)
    resolveLatest({ items: [{ id: 'latest' }], summary: { source: 'latest' }, bySource: [] })
    await latestRequest
    expect(wrapper.vm.suspectItems).toEqual([{ id: 'latest' }])
    expect(wrapper.vm.suspectSummary).toEqual({ source: 'latest' })
    expect(wrapper.vm.suspectLoading).toBe(false)
    wrapper.unmount()
  })

  it('renders quarantine summary and merges live dq quarantine events', async () => {
    analysisApi.getDqQuarantine.mockResolvedValue({
      data: {
        summary: {
          quarantined_last_24h: 7,
          total_quarantined: 18,
          affected_symbols: 3,
          affected_sources: 2,
          avg_rejected_dq_score: 0.42,
          latest_quarantined_at: 1713600000000
        },
        incident: {
          status: 'WATCH',
          statusReason: 'quarantineWarning=7/5',
          recentQuarantinedEvents: 7
        },
        remediation: {
          active: true,
          action: 'SUPPRESS_SYMBOLS',
          exchange: 'OKX',
          forceLoadShedding: false,
          suppressedSymbolCount: 1,
          reason: 'dqIncident=WATCH,exchange=OKX'
        },
        remediationHistory: [
          {
            changeType: 'UPDATED',
            triggerType: 'SCHEDULED_REFRESH',
            previousAction: 'PAUSE_EXCHANGE_AND_REDUCE_LOAD',
            previousExchange: 'OKX',
            previousSuppressedSymbols: ['BTC-USDT'],
            action: 'REDUCE_LOAD_AND_SUPPRESS_SYMBOLS',
            scope: 'SYMBOL',
            exchange: 'OKX',
            suppressedSymbolCount: 1,
            pauseExchange: false,
            manualOverrideExpired: true,
            recoveryReason: 'manualOverrideExpired',
            manualOverrideOperator: 'ops-amy',
            manualOverrideTicketId: 'INC-42',
            updatedAt: 1713600000000
          }
        ],
        manualOverride: {
          active: true,
          action: 'PAUSE_EXCHANGE_AND_REDUCE_LOAD',
          exchange: 'OKX',
          operator: 'ops-amy',
          ticketId: 'INC-42',
          note: 'manual containment'
        },
        manualOverrideHistory: [
          {
            changeType: 'MANUAL_EXPIRED',
            action: 'PAUSE_EXCHANGE_AND_REDUCE_LOAD',
            exchange: 'OKX',
            operator: 'ops-amy',
            ticketId: 'INC-42',
            expireAt: 1713600000000,
            updatedAt: 1713600000000
          }
        ],
        acknowledgement: {
          active: true,
          operator: 'ops-bob',
          ticketId: 'INC-43',
          note: 'triaged and watching',
          incidentStatus: 'WATCH'
        },
        acknowledgementHistory: [
          {
            changeType: 'ACKNOWLEDGED',
            operator: 'ops-bob',
            ticketId: 'INC-43',
            note: 'triaged and watching',
            updatedAt: 1713600000000
          }
        ],
        topReasons: [{ reason_code: 'LOW_DQ_SCORE', rejected_count: 5, affected_symbols: 2 }],
        items: [
          { std_symbol: 'BTC-USDT', exchange: 'OKX', reason_code: 'LOW_DQ_SCORE', dq_score: 0.31 }
        ]
      }
    })
    analysisApi.getDqAutonomyStatus.mockResolvedValue({
      data: {
        ready: true,
        status: 'PASS',
        remediationActive: true,
        collectorReachable: true,
        collectorCommandObserved: true,
        collectorCompliant: true,
        collectorRole: 'LEADER',
        expectedAction: 'SUPPRESS_SYMBOLS',
        expectedExchange: 'OKX',
        expectedSuppressedSymbols: ['BTC-USDT'],
        reasons: []
      }
    })

    const wrapper = shallowMount(DqQuarantineWorkbench, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
          'el-row': makeComponent('ElRow'),
          'el-col': makeComponent('ElCol'),
          'el-card': makeComponent('ElCard'),
          'el-form': makeComponent('ElForm'),
          'el-form-item': makeComponent('ElFormItem'),
          'el-select': makeComponent('ElSelect'),
          'el-option': makeComponent('ElOption'),
          'el-input': makeComponent('ElInput'),
          'el-input-number': makeComponent('ElInputNumber'),
          'el-switch': makeComponent('ElSwitch'),
          'el-button': makeComponent('ElButton'),
          'el-tag': makeComponent('ElTag'),
          'el-table': makeComponent('ElTable'),
          'el-table-column': makeStaticComponent('ElTableColumn'),
          SymbolSelector: makeComponent('SymbolSelector')
        },
        directives: {
          loading: () => {}
        }
      }
    })

    await flushPromises()

    const realtimeStatus = wrapper.findComponent({ name: 'RealtimeStatusCard' })
    expect(realtimeStatus.attributes('class')).toContain('realtime-link-card')
    expect(realtimeStatus.attributes('class')).not.toContain('live')

    expect(wrapper.text()).toContain('24h 隔离事件')
    expect(wrapper.text()).toContain('自动升级态')
    expect(wrapper.text()).toContain('自动处置基线')
    expect(wrapper.text()).toContain('人工接管态')
    expect(wrapper.text()).toContain('事件确认态')
    expect(wrapper.text()).toContain('SUPPRESS_SYMBOLS')
    expect(wrapper.text()).toContain('人工接管与回切')
    expect(wrapper.text()).toContain('事件确认与追责')
    expect(wrapper.text()).toContain('最近处置审计')
    expect(wrapper.text()).toContain('人工接管审计')
    expect(wrapper.text()).toContain('事件确认审计')
    expect(wrapper.text()).toContain('自治闭环校验')
    expect(wrapper.text()).toContain('采集执行闭环')
    expect(wrapper.text()).toContain('采集器已执行')
    expect(wrapper.text()).toContain('UPDATED')
    expect(wrapper.text()).toContain('来源：定时刷新')
    expect(wrapper.text()).toContain(
      '前态：PAUSE_EXCHANGE_AND_REDUCE_LOAD / OKX → REDUCE_LOAD_AND_SUPPRESS_SYMBOLS / OKX'
    )
    expect(wrapper.text()).toContain('恢复原因：人工接管已过期')
    expect(wrapper.text()).toContain('ops-amy / INC-42')
    expect(wrapper.text()).toContain('自然过期')
    expect(wrapper.text()).toContain('Top 隔离原因')
    expect(wrapper.text()).toContain('LOW_DQ_SCORE')
    expect(wrapper.text()).toContain('DQ 隔离工作台')

    websocketState.handlers.get('dqQuarantine')?.({
      stdSymbol: 'ETH-USDT',
      sourceExchange: 'Bybit',
      reasonCode: 'INVALID_PRICE',
      dqScore: 0.12,
      quarantinedAt: 1713601000000
    })

    await flushPromises()
    expect(wrapper.text()).toContain('最近实时事件')

    websocketState.handlers.get('dqIncident')?.({
      status: 'ALERT',
      statusReason: 'quarantineBurst=12/8',
      recentQuarantinedEvents: 12,
      remediation: {
        active: true,
        action: 'REDUCE_LOAD_AND_SUPPRESS_SYMBOLS',
        exchange: 'BYBIT',
        forceLoadShedding: true,
        suppressedSymbolCount: 2
      },
      manualOverride: {
        active: true,
        action: 'PAUSE_EXCHANGE_AND_REDUCE_LOAD',
        exchange: 'BYBIT',
        operator: 'ops-amy'
      },
      acknowledgement: {
        active: true,
        operator: 'ops-bob',
        ticketId: 'INC-43'
      }
    })

    await flushPromises()
    expect(wrapper.text()).toContain('ALERT')
    expect(wrapper.text()).toContain('REDUCE_LOAD_AND_SUPPRESS_SYMBOLS')
  })

  it('keeps the latest quarantine refresh from being overwritten by an obsolete response', async () => {
    analysisApi.getDqQuarantine.mockResolvedValueOnce({ data: { summary: {} } })
    analysisApi.getDqAutonomyStatus.mockResolvedValue({ data: {} })
    let resolveOld
    let resolveLatest
    analysisApi.getDqQuarantine
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveOld = resolve
          })
      )
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveLatest = resolve
          })
      )
    const wrapper = shallowMount(DqQuarantineWorkbench, {
      global: { stubs: { PageShell: makeComponent('PageShell') } }
    })
    await flushPromises()
    const oldRequest = wrapper.vm.loadData()
    const latestRequest = wrapper.vm.loadData()
    resolveLatest({ data: { summary: { quarantined_last_24h: 9 }, items: [] } })
    await latestRequest
    resolveOld({ data: { summary: { quarantined_last_24h: 1 }, items: [] } })
    await oldRequest
    expect(wrapper.vm.summary.quarantined_last_24h).toBe(9)
    expect(wrapper.vm.loading).toBe(false)
    wrapper.unmount()
  })

  it(' renders cross-source suspect card with sigma formatting and source-chip filtering', async () => {
    analysisApi.getDqQuarantine.mockResolvedValue({ data: {} })
    analysisApi.getDqAutonomyStatus.mockResolvedValue({ data: {} })
    monitorApi.getDqSuspectEvents.mockResolvedValue({
      summary: { total_events: 3, max_deviation_sigma: 4.2 },
      bySource: [{ suspect_source: 'Binance', event_count: 2, max_deviation_sigma: 4.2 }],
      items: [
        {
          event_id: 'e-1',
          event_time: 1713600000000,
          symbol: 'BTC-USDT',
          source: 'Binance',
          source_median: '100.1',
          consensus_median: '99.2',
          deviation_sigma: 4.2
        }
      ]
    })

    const wrapper = shallowMount(DqQuarantineWorkbench, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
          'el-row': makeComponent('ElRow'),
          'el-col': makeComponent('ElCol'),
          'el-card': makeComponent('ElCard'),
          'el-form': makeComponent('ElForm'),
          'el-form-item': makeComponent('ElFormItem'),
          'el-select': makeComponent('ElSelect'),
          'el-option': makeComponent('ElOption'),
          'el-input': makeComponent('ElInput'),
          'el-input-number': makeComponent('ElInputNumber'),
          'el-switch': makeComponent('ElSwitch'),
          'el-button': makeComponent('ElButton'),
          'el-tag': makeComponent('ElTag'),
          'el-table': makeComponent('ElTable'),
          'el-table-column': makeStaticComponent('ElTableColumn'),
          SymbolSelector: makeComponent('SymbolSelector')
        },
        directives: {
          loading: () => {}
        }
      }
    })

    await flushPromises()

    expect(wrapper.text()).toContain('24h 跨源可疑')
    expect(wrapper.text()).toContain('跨源可疑事件')
    expect(wrapper.text()).toContain('Binance')
    expect(wrapper.text()).toContain('4.20σ')

    // 点击源芯片 → 以 source 过滤重新拉取 suspect
    const chip = wrapper.findAll('button.reason-chip').find((b) => b.text().includes('Binance'))
    expect(chip).toBeTruthy()
    await chip.trigger('click')
    await flushPromises()
    const lastCall = monitorApi.getDqSuspectEvents.mock.calls.at(-1)[0]
    expect(lastCall.source).toBe('Binance')
  })

  it(' keeps quarantine main data healthy when suspect request fails', async () => {
    analysisApi.getDqQuarantine.mockResolvedValue({
      data: { summary: { quarantined_last_24h: 7 } }
    })
    analysisApi.getDqAutonomyStatus.mockResolvedValue({ data: {} })
    monitorApi.getDqSuspectEvents.mockRejectedValue(new Error('suspect down'))

    const wrapper = shallowMount(DqQuarantineWorkbench, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
          'el-row': makeComponent('ElRow'),
          'el-col': makeComponent('ElCol'),
          'el-card': makeComponent('ElCard'),
          'el-form': makeComponent('ElForm'),
          'el-form-item': makeComponent('ElFormItem'),
          'el-select': makeComponent('ElSelect'),
          'el-option': makeComponent('ElOption'),
          'el-input': makeComponent('ElInput'),
          'el-input-number': makeComponent('ElInputNumber'),
          'el-switch': makeComponent('ElSwitch'),
          'el-button': makeComponent('ElButton'),
          'el-tag': makeComponent('ElTag'),
          'el-table': makeComponent('ElTable'),
          'el-table-column': makeStaticComponent('ElTableColumn'),
          SymbolSelector: makeComponent('SymbolSelector')
        },
        directives: {
          loading: () => {}
        }
      }
    })

    await flushPromises()

    expect(wrapper.text()).toContain('24h 隔离事件')
    expect(wrapper.text()).toContain('跨源可疑数据暂不可用（不影响隔离主数据）')
  })

  it('keeps a retryable page error when the quarantine main source fails', async () => {
    analysisApi.getDqQuarantine.mockRejectedValue(new Error('quarantine unavailable'))
    analysisApi.getDqAutonomyStatus.mockResolvedValue({ data: {} })

    const wrapper = shallowMount(DqQuarantineWorkbench, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell')
        }
      }
    })
    await flushPromises()

    expect(wrapper.vm.loadError).toBe('quarantine unavailable')
  })
})

describe('DQ operation lifetime', () => {
  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
  })
  const operations = [
    ['handleApplyManualOverride', 'applyManualDqOverride', 'manualOverride'],
    ['handleReleaseManualOverride', 'releaseManualDqOverride', 'manualOverride'],
    ['handleAcknowledgeIncident', 'acknowledgeDqIncident', 'acknowledgement']
  ]
  const mountReady = async () => {
    vi.clearAllMocks()
    analysisApi.getDqQuarantine.mockResolvedValue({ data: {} })
    analysisApi.getDqAutonomyStatus.mockResolvedValue({ data: {} })
    monitorApi.getDqSuspectEvents.mockResolvedValue({ items: [], summary: {}, bySource: [] })
    const wrapper = shallowMount(DqQuarantineWorkbench, {
      global: { stubs: { PageShell: makeComponent('PageShell') } }
    })
    await flushPromises()
    return wrapper
  }
  it.each([{ items: [] }, { items: [{ std_symbol: 'BTC-USDT' }] }])(
    'marks retained main snapshots stale, including empty snapshots: $items',
    async ({ items }) => {
      const wrapper = await mountReady()
      analysisApi.getDqQuarantine.mockResolvedValueOnce({ items })
      await wrapper.vm.loadData()
      const updatedAt = wrapper.vm.quarantineDataState.updatedAt
      expect(updatedAt).toEqual(expect.any(Number))
      analysisApi.getDqQuarantine.mockRejectedValueOnce(new Error('offline'))
      await wrapper.vm.loadData()
      expect(wrapper.vm.quarantineDataState).toMatchObject({
        state: 'stale',
        isStale: true,
        updatedAt,
        retryable: true
      })
      expect(wrapper.vm.items).toEqual(items)
      websocketState.handlers.get('dqQuarantine')({ stdSymbol: 'BTC-USDT', quarantinedAt: 123 })
      expect(wrapper.vm.quarantineDataState).toMatchObject({ state: 'stale', updatedAt })
      await wrapper.vm.loadData()
      expect(wrapper.vm.quarantineDataState.isStale).toBe(false)
      analysisApi.getDqQuarantine.mockRejectedValueOnce({ status: 403 })
      await wrapper.vm.loadData()
      expect(wrapper.vm.quarantineDataState).toMatchObject({
        state: 'permission-denied',
        isStale: false,
        updatedAt: null
      })
      wrapper.unmount()
    }
  )
  it.each([{ items: [] }, { items: [{ symbol: 'BTC-USDT' }] }])(
    'marks retained suspect snapshots stale and clears time on query changes: $items',
    async ({ items }) => {
      const wrapper = await mountReady()
      monitorApi.getDqSuspectEvents.mockResolvedValueOnce({ summary: {}, bySource: [], items })
      await wrapper.vm.loadSuspect()
      const updatedAt = wrapper.vm.suspectDataState.updatedAt
      expect(updatedAt).toEqual(expect.any(Number))
      monitorApi.getDqSuspectEvents.mockRejectedValueOnce(new Error('offline'))
      await wrapper.vm.loadSuspect()
      expect(wrapper.vm.suspectDataState).toMatchObject({
        state: 'stale',
        isStale: true,
        updatedAt
      })
      expect(wrapper.vm.suspectItems).toEqual(items)
      wrapper.vm.suspectFilter.source = 'OTHER'
      monitorApi.getDqSuspectEvents.mockRejectedValueOnce(new Error('offline'))
      await wrapper.vm.loadSuspect()
      expect(wrapper.vm.suspectDataState).toMatchObject({
        state: 'degraded',
        isStale: false,
        updatedAt: null
      })
      await wrapper.vm.loadSuspect()
      expect(wrapper.vm.suspectDataState.isStale).toBe(false)
      wrapper.unmount()
    }
  )
  it.each([
    { status: 401 },
    { status: 403 },
    { response: { status: 401 } },
    { response: { status: 403 } }
  ])('isolates suspect access denial %j from the main workspace', async (error) => {
    const wrapper = await mountReady()
    wrapper.vm.items = [{ std_symbol: 'MAIN' }]
    wrapper.vm.suspectItems = [{ symbol: 'OLD' }]
    wrapper.vm.suspectSummary = { total_events: 99 }
    wrapper.vm.suspectBySource = [{ suspect_source: 'OLD' }]
    monitorApi.getDqSuspectEvents.mockRejectedValueOnce(error)
    await wrapper.vm.loadSuspect()
    expect(wrapper.vm.suspectDataState).toMatchObject({
      state: 'permission-denied',
      data: null,
      retryable: false
    })
    expect(wrapper.vm.suspectItems).toEqual([])
    expect(wrapper.vm.suspectSummary).toEqual({})
    expect(wrapper.vm.suspectBySource).toEqual([])
    expect(wrapper.vm.quarantineDataState.state).toBe('success')
    expect(wrapper.vm.items).toEqual([{ std_symbol: 'MAIN' }])
    const calls = monitorApi.getDqSuspectEvents.mock.calls.length
    await wrapper.vm.loadData()
    expect(monitorApi.getDqSuspectEvents).toHaveBeenCalledTimes(calls)
    monitorApi.getDqSuspectEvents.mockRejectedValueOnce(new Error('offline'))
    await wrapper.vm.loadSuspect()
    expect(wrapper.vm.suspectDataState.state).toBe('permission-denied')
    await wrapper.vm.loadSuspect()
    expect(wrapper.vm.suspectDataState.state).toBe('empty')
    await wrapper.vm.loadData()
    expect(monitorApi.getDqSuspectEvents).toHaveBeenCalledTimes(calls + 3)
    wrapper.unmount()
  })
  it('rejects an older suspect success after a newer denial', async () => {
    const wrapper = await mountReady()
    let resolve
    monitorApi.getDqSuspectEvents
      .mockImplementationOnce(
        () =>
          new Promise((yes) => {
            resolve = yes
          })
      )
      .mockRejectedValueOnce({ status: 403 })
    const old = wrapper.vm.loadSuspect()
    await wrapper.vm.loadSuspect()
    resolve({ summary: { total_events: 99 }, items: [{ symbol: 'OLD' }], bySource: [] })
    await old
    expect(wrapper.vm.suspectDataState).toMatchObject({ state: 'permission-denied', data: null })
    expect(wrapper.vm.suspectSummary).toEqual({})
    wrapper.unmount()
  })
  it('prioritizes access denial when another main read fails first', async () => {
    const wrapper = await mountReady()
    analysisApi.getDqQuarantine.mockRejectedValueOnce(new Error('offline'))
    analysisApi.getDqAutonomyStatus.mockRejectedValueOnce({ status: 403 })
    await wrapper.vm.loadData()
    expect(wrapper.vm.quarantineDataState.state).toBe('permission-denied')
    wrapper.unmount()
  })
  it('pauses automatic reads while denied and resumes after a successful manual check', async () => {
    vi.useFakeTimers()
    const wrapper = await mountReady()
    analysisApi.getDqQuarantine.mockRejectedValueOnce({ status: 403 })
    await wrapper.vm.loadData()
    const calls = analysisApi.getDqQuarantine.mock.calls.length
    await vi.advanceTimersByTimeAsync(120000)
    expect(analysisApi.getDqQuarantine).toHaveBeenCalledTimes(calls)
    await wrapper.vm.loadData()
    await vi.advanceTimersByTimeAsync(60000)
    expect(analysisApi.getDqQuarantine).toHaveBeenCalledTimes(calls + 2)
    wrapper.unmount()
  })
  it('does not restore a pending suspect response after a main denial', async () => {
    const wrapper = await mountReady()
    let resolve
    monitorApi.getDqSuspectEvents.mockImplementationOnce(
      () =>
        new Promise((yes) => {
          resolve = yes
        })
    )
    analysisApi.getDqQuarantine.mockRejectedValueOnce({ status: 403 })
    await wrapper.vm.loadData()
    resolve({ items: [{ symbol: 'OLD' }], summary: { total_events: 5 }, bySource: [] })
    await flushPromises()
    expect(wrapper.vm.suspectItems).toEqual([])
    expect(wrapper.vm.suspectSummary).toEqual({})
    wrapper.unmount()
  })
  for (const [handler, api, state] of operations) {
    it(`${handler} ignores a success from before denial even after access recovers`, async () => {
      const wrapper = await mountReady()
      const success = vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
      let resolve
      analysisApi[api].mockImplementationOnce(
        () =>
          new Promise((yes) => {
            resolve = yes
          })
      )
      const pending = wrapper.vm[handler]()
      analysisApi.getDqQuarantine.mockRejectedValueOnce({ status: 403 })
      await wrapper.vm.loadData()
      await wrapper.vm.loadData()
      const calls = analysisApi.getDqQuarantine.mock.calls.length
      resolve({ active: true, operator: 'obsolete' })
      await pending
      expect(wrapper.vm[state]).toEqual({})
      expect(success).not.toHaveBeenCalled()
      expect(analysisApi.getDqQuarantine).toHaveBeenCalledTimes(calls)
      expect(wrapper.vm.actionLoading).toBe(false)
      wrapper.unmount()
    })
  }
  it.each(
    ['getDqQuarantine', 'getDqAutonomyStatus'].flatMap((endpoint) =>
      [401, 403].flatMap((status) => [
        { endpoint, error: { status } },
        { endpoint, error: { response: { status } } }
      ])
    )
  )(
    'clears restricted content after $endpoint denies access: $error',
    async ({ endpoint, error }) => {
      const wrapper = await mountReady()
      wrapper.vm.items = [{ std_symbol: 'OLD' }]
      wrapper.vm.incident = { status: 'ALERT' }
      wrapper.vm.suspectItems = [{ symbol: 'OLD' }]
      wrapper.vm.manualForm.note = 'restricted note'
      analysisApi[endpoint].mockRejectedValueOnce(error)
      await wrapper.vm.loadData()
      await flushPromises()
      expect(wrapper.vm.quarantineDataState).toMatchObject({
        state: 'permission-denied',
        data: null,
        retryable: false
      })
      expect(wrapper.vm.items).toEqual([])
      expect(wrapper.vm.incident).toEqual({})
      expect(wrapper.vm.suspectItems).toEqual([])
      expect(wrapper.vm.manualForm.note).toBe('')
      expect(wrapper.find('.stats-bar').exists()).toBe(false)
      expect(wrapper.findComponent({ name: 'LoadErrorPlaceholder' }).exists()).toBe(true)
      websocketState.handlers.get('dqQuarantine')({ stdSymbol: 'LATE', quarantinedAt: 1 })
      websocketState.handlers.get('dqIncident')({ status: 'ALERT' })
      expect(wrapper.vm.items).toEqual([])
      expect(wrapper.vm.incident).toEqual({})
      for (const [handler, api] of operations) {
        await wrapper.vm[handler]()
        expect(analysisApi[api]).not.toHaveBeenCalled()
      }
      analysisApi[endpoint].mockRejectedValueOnce(new Error('offline'))
      await wrapper.vm.loadData()
      expect(wrapper.vm.quarantineDataState.state).toBe('permission-denied')
      await wrapper.vm.loadData()
      expect(wrapper.vm.quarantineDataState.state).toBe('empty')
      wrapper.unmount()
    }
  )
  it('keeps drafts out of refresh requests and live filters until query submission', async () => {
    const wrapper = await mountReady()
    wrapper.vm.queryForm.symbol = 'ETH-USDT'
    expect(wrapper.vm.hasFilters).toBe(false)
    await wrapper.vm.loadData()
    expect(analysisApi.getDqQuarantine.mock.calls.at(-1)[0]).not.toHaveProperty('symbol')
    expect(monitorApi.getDqSuspectEvents.mock.calls.at(-1)[0]).not.toHaveProperty('symbol')
    websocketState.handlers.get('dqQuarantine')({ stdSymbol: 'BTC-USDT', quarantinedAt: 1000 })
    expect(wrapper.vm.items[0].std_symbol).toBe('BTC-USDT')
    await wrapper.vm.handleQuery()
    await flushPromises()
    expect(analysisApi.getDqQuarantine.mock.calls.at(-1)[0].symbol).toBe('ETH-USDT')
    expect(monitorApi.getDqSuspectEvents.mock.calls.at(-1)[0].symbol).toBe('ETH-USDT')
    websocketState.handlers.get('dqQuarantine')({ stdSymbol: 'BTC-USDT', quarantinedAt: 2000 })
    expect(wrapper.vm.items).toEqual([])
    wrapper.unmount()
  })
  it.each(['symbol', 'exchange', 'reasonCode'])(
    'clears prior query data when submitting a new %s',
    async (field) => {
      const wrapper = await mountReady()
      wrapper.vm.items = [{ std_symbol: 'OLD' }]
      wrapper.vm.summary = { quarantined_last_24h: 99 }
      wrapper.vm.topReasons = [{ reason_code: 'OLD' }]
      let reject
      analysisApi.getDqQuarantine.mockImplementationOnce(
        () =>
          new Promise((_resolve, no) => {
            reject = no
          })
      )
      wrapper.vm.queryForm[field] = 'NEW'
      const pending = wrapper.vm.handleQuery()
      expect(wrapper.vm.items).toEqual([])
      expect(wrapper.vm.summary).toEqual({})
      expect(wrapper.vm.topReasons).toEqual([])
      reject(new Error('new query unavailable'))
      await pending
      await flushPromises()
      expect(wrapper.vm.items).toEqual([])
      wrapper.unmount()
    }
  )
  it('preserves zero-valued camelCase fields over snake_case fallbacks', async () => {
    const wrapper = await mountReady()
    websocketState.handlers.get('dqQuarantine')({
      stdSymbol: 'BTC-USDT',
      quarantinedAt: 1000,
      eventTime: 0,
      event_time: 9,
      tradeId: 0,
      trade_id: 9,
      quoteQty: 0,
      quote_qty: 9,
      latencyMs: 0,
      latency_ms: 9,
      dqScore: 0,
      dq_score: 0.9
    })
    expect(wrapper.vm.items[0]).toMatchObject({
      event_time: 0,
      trade_id: 0,
      quote_qty: 0,
      latency_ms: 0,
      dq_score: 0
    })
    wrapper.unmount()
  })
  it('applies shortcuts without submitting unrelated draft fields', async () => {
    const wrapper = await mountReady()
    wrapper.vm.queryForm.symbol = 'BTC-USDT'
    await wrapper.vm.handleQuery()
    wrapper.vm.queryForm.exchange = 'OKX'
    await wrapper.vm.applyReason('LOW_DQ_SCORE')
    expect(analysisApi.getDqQuarantine.mock.calls.at(-1)[0]).toEqual({
      limit: 120,
      symbol: 'BTC-USDT',
      reasonCode: 'LOW_DQ_SCORE'
    })
    wrapper.vm.queryForm.exchange = 'Bybit'
    await wrapper.vm.clearFilter('reasonCode')
    expect(analysisApi.getDqQuarantine.mock.calls.at(-1)[0]).toEqual({
      limit: 120,
      symbol: 'BTC-USDT'
    })
    wrapper.unmount()
  })
  it('clears suspect data when changing its source even if the new request fails', async () => {
    const wrapper = await mountReady()
    wrapper.vm.suspectItems = [{ source: 'old' }]
    wrapper.vm.suspectSummary = { total_events: 10 }
    wrapper.vm.suspectBySource = [{ suspect_source: 'old' }]
    monitorApi.getDqSuspectEvents.mockRejectedValueOnce(new Error('offline'))
    wrapper.vm.applySuspectSource('OKX')
    expect(wrapper.vm.suspectItems).toEqual([])
    expect(wrapper.vm.suspectSummary).toEqual({})
    expect(wrapper.vm.suspectBySource).toEqual([])
    await flushPromises()
    expect(wrapper.vm.suspectItems).toEqual([])
    expect(wrapper.vm.suspectLoadFailed).toBe(true)
    wrapper.unmount()
  })
  for (const [handler, api, state] of operations) {
    it(`${handler} updates the current page and refreshes after success`, async () => {
      const wrapper = await mountReady()
      const success = vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
      analysisApi[api].mockResolvedValueOnce({ active: true, operator: 'current' })
      await wrapper.vm[handler]()
      expect(wrapper.vm[state]).toMatchObject({ active: true, operator: 'current' })
      expect(success).toHaveBeenCalledOnce()
      expect(analysisApi.getDqQuarantine).toHaveBeenCalledTimes(2)
      expect(wrapper.vm.actionLoading).toBe(false)
      wrapper.unmount()
    })
    it.each(['resolve', 'reject'])(
      `${handler} ignores late %s after leaving the page`,
      async (completion) => {
        const wrapper = await mountReady()
        const success = vi.spyOn(ElMessage, 'success').mockImplementation(() => {})
        const error = vi.spyOn(ElMessage, 'error').mockImplementation(() => {})
        let resolve, reject
        analysisApi[api].mockImplementationOnce(
          () =>
            new Promise((yes, no) => {
              resolve = yes
              reject = no
            })
        )
        const vm = wrapper.vm
        const before = { ...vm[state] }
        const pending = vm[handler]()
        wrapper.unmount()
        if (completion === 'resolve') resolve({ data: { active: true, operator: 'late' } })
        else reject(new Error('late failure'))
        await pending
        expect(vm[state]).toEqual(before)
        expect(success).not.toHaveBeenCalled()
        expect(error).not.toHaveBeenCalled()
        expect(analysisApi.getDqQuarantine).toHaveBeenCalledTimes(1)
        success.mockRestore()
        error.mockRestore()
      }
    )
    it(`${handler} refuses duplicate and post-unmount operations`, async () => {
      const wrapper = await mountReady()
      let resolve
      analysisApi[api].mockImplementation(
        () =>
          new Promise((yes) => {
            resolve = yes
          })
      )
      const vm = wrapper.vm
      const pending = vm[handler]()
      void vm[handler]()
      expect(analysisApi[api]).toHaveBeenCalledTimes(1)
      wrapper.unmount()
      resolve({ data: {} })
      await pending
      await vm[handler]()
      expect(analysisApi[api]).toHaveBeenCalledTimes(1)
    })
  }
  it.each([
    { remediation: { active: 'false' } },
    { manualOverride: [] },
    { acknowledgement: { active: 1 } }
  ])(
    'rejects malformed live incident state without corrupting the current snapshot: %j',
    async (invalid) => {
      const wrapper = await mountReady()
      const before = { ...wrapper.vm.incident }
      const manual = { ...wrapper.vm.manualOverride }
      websocketState.handlers.get('dqIncident')({ status: 'ALERT', ...invalid })
      expect(wrapper.vm.incident).toEqual(before)
      expect(wrapper.vm.manualOverride).toEqual(manual)
      wrapper.unmount()
    }
  )
  it('replays matching live rows and partial incident updates over a pending snapshot', async () => {
    const wrapper = await mountReady()
    let resolve
    analysisApi.getDqQuarantine.mockImplementationOnce(
      () =>
        new Promise((yes) => {
          resolve = yes
        })
    )
    const pending = wrapper.vm.loadData()
    websocketState.handlers.get('dqQuarantine')({
      stdSymbol: 'BTC-USDT',
      quarantinedAt: 10,
      reasonCode: 'LOW',
      sourceExchange: 'OKX'
    })
    websocketState.handlers.get('dqIncident')({
      status: 'ALERT',
      remediation: { active: true },
      manualOverride: { operator: 'live' }
    })
    websocketState.handlers.get('dqIncident')({
      status: 'RECOVERING',
      remediation: { reason: 'latest' },
      acknowledgement: { active: true }
    })
    resolve({
      items: [],
      incident: { status: 'STARTING' },
      remediation: { active: false, reason: 'old' },
      manualOverride: { operator: 'old' },
      acknowledgement: { active: false }
    })
    await pending
    expect(wrapper.vm.items).toHaveLength(1)
    expect(wrapper.vm.items[0].std_symbol).toBe('BTC-USDT')
    expect(wrapper.vm.incident.status).toBe('RECOVERING')
    expect(wrapper.vm.remediation).toMatchObject({ active: true, reason: 'latest' })
    expect(wrapper.vm.manualOverride.operator).toBe('live')
    expect(wrapper.vm.acknowledgement.active).toBe(true)
    await wrapper.vm.loadData()
    expect(wrapper.vm.items).toEqual([])
    wrapper.unmount()
  })
  it('bounds pending live rows and deduplicates them against the REST snapshot', async () => {
    const wrapper = await mountReady()
    let resolve
    analysisApi.getDqQuarantine.mockImplementationOnce(
      () =>
        new Promise((yes) => {
          resolve = yes
        })
    )
    const pending = wrapper.vm.loadData()
    for (let index = 0; index < 130; index++)
      websocketState.handlers.get('dqQuarantine')({
        stdSymbol: 'BTC-USDT',
        quarantinedAt: index,
        reasonCode: 'LOW',
        sourceExchange: 'OKX'
      })
    resolve({
      items: [{ std_symbol: 'BTC-USDT', quarantined_at: 129, reason_code: 'LOW', exchange: 'OKX' }]
    })
    await pending
    expect(wrapper.vm.items).toHaveLength(120)
    expect(wrapper.vm.items[0].quarantined_at).toBe(129)
    expect(wrapper.vm.items.at(-1).quarantined_at).toBe(10)
    wrapper.unmount()
  })
  it('does not replay previous-query events or let an older request clear the current buffer', async () => {
    const wrapper = await mountReady()
    let oldResolve, newResolve
    analysisApi.getDqQuarantine.mockImplementationOnce(
      () =>
        new Promise((yes) => {
          oldResolve = yes
        })
    )
    const oldPending = wrapper.vm.loadData()
    websocketState.handlers.get('dqQuarantine')({ stdSymbol: 'BTC-USDT', quarantinedAt: 1 })
    analysisApi.getDqQuarantine.mockImplementationOnce(
      () =>
        new Promise((yes) => {
          newResolve = yes
        })
    )
    wrapper.vm.queryForm.symbol = 'ETH-USDT'
    const newPending = wrapper.vm.handleQuery()
    websocketState.handlers.get('dqQuarantine')({ stdSymbol: 'ETH-USDT', quarantinedAt: 2 })
    oldResolve({ items: [] })
    await oldPending
    newResolve({ items: [] })
    await newPending
    expect(wrapper.vm.items.map((item) => item.std_symbol)).toEqual(['ETH-USDT'])
    wrapper.unmount()
  })
  it.each([403, 503])(
    'clears pending events after a %s response before recovery',
    async (status) => {
      const wrapper = await mountReady()
      let reject
      analysisApi.getDqQuarantine.mockImplementationOnce(
        () =>
          new Promise((_, no) => {
            reject = no
          })
      )
      const pending = wrapper.vm.loadData()
      websocketState.handlers.get('dqQuarantine')({ stdSymbol: 'BTC-USDT', quarantinedAt: 1 })
      websocketState.handlers.get('dqIncident')({
        status: 'ALERT',
        manualOverride: { operator: 'live' }
      })
      reject({ status })
      await pending
      expect(wrapper.vm.items).toHaveLength(status === 403 ? 0 : 1)
      analysisApi.getDqQuarantine.mockResolvedValueOnce({
        items: [],
        incident: { status: 'NORMAL' },
        manualOverride: { operator: 'rest' }
      })
      await wrapper.vm.loadData()
      expect(wrapper.vm.items).toEqual([])
      expect(wrapper.vm.incident.status).toBe('NORMAL')
      expect(wrapper.vm.manualOverride.operator).toBe('rest')
      wrapper.unmount()
    }
  )
  it('does not apply a pending snapshot or replay events after unmount', async () => {
    const wrapper = await mountReady()
    let resolve
    analysisApi.getDqQuarantine.mockImplementationOnce(
      () =>
        new Promise((yes) => {
          resolve = yes
        })
    )
    const vm = wrapper.vm
    const pending = vm.loadData()
    websocketState.handlers.get('dqQuarantine')({ stdSymbol: 'BTC-USDT', quarantinedAt: 1 })
    websocketState.handlers.get('dqIncident')({ status: 'ALERT' })
    const items = vm.items
    const incident = vm.incident
    wrapper.unmount()
    resolve({ items: [], incident: { status: 'NORMAL' } })
    await pending
    expect(vm.items).toBe(items)
    expect(vm.incident).toBe(incident)
  })
  it('prevents read requests and captured socket callbacks after unmount', async () => {
    const wrapper = await mountReady()
    const vm = wrapper.vm
    const dq = websocketState.handlers.get('dqQuarantine')
    const incident = websocketState.handlers.get('dqIncident')
    const disconnect = websocketState.handlers.get('disconnect')
    const beforeIncident = { ...vm.incident }
    const connected = vm.wsConnected
    wrapper.unmount()
    await vm.loadData()
    await vm.loadSuspect()
    dq({ stdSymbol: 'BTC-USDT', quarantinedAt: 1000 })
    incident({ status: 'ALERT' })
    disconnect()
    expect(vm.items).toEqual([])
    expect(vm.incident).toEqual(beforeIncident)
    expect(vm.wsConnected).toBe(connected)
    expect(analysisApi.getDqQuarantine).toHaveBeenCalledTimes(1)
    expect(monitorApi.getDqSuspectEvents).toHaveBeenCalledTimes(1)
  })
})
