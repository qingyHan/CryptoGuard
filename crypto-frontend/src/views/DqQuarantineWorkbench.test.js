import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import DqQuarantineWorkbench from '@/features/dq/DqQuarantineWorkbenchWorkspace.vue'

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
    // [P5-A7] 默认给 suspect 一个空成功响应，避免既有用例受未 stub 的新请求影响
    monitorApi.getDqSuspectEvents.mockResolvedValue({
      data: { summary: {}, bySource: [], items: [] }
    })
    websocketState.handlers.clear()
    websocketState.connected = true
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

  it('[P5-A7] renders cross-source suspect card with sigma formatting and source-chip filtering', async () => {
    analysisApi.getDqQuarantine.mockResolvedValue({ data: {} })
    analysisApi.getDqAutonomyStatus.mockResolvedValue({ data: {} })
    monitorApi.getDqSuspectEvents.mockResolvedValue({
      data: {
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

  it('[P5-A7] keeps quarantine main data healthy when suspect request fails', async () => {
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
