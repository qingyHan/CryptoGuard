import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import WhyDrawer from './WhyDrawer.vue'
import modelPrediction from '../../../../../crypto-api-service/src/test/resources/contracts/model-prediction.json'

const cognitionApi = vi.hoisted(() => ({
  getWhyAnalysis: vi.fn(),
  trackKpiEvent: vi.fn(),
  submitFeedback: vi.fn()
}))

const elementPlus = vi.hoisted(() => ({
  ElMessage: Object.assign(vi.fn(), {
    success: vi.fn(),
    error: vi.fn(),
    warning: vi.fn()
  })
}))

vi.mock('@/api/cognition', () => cognitionApi)

vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    ElMessage: elementPlus.ElMessage
  }
})

const DrawerStub = {
  props: ['modelValue'],
  template: '<section class="drawer-stub"><slot /></section>'
}

const ButtonStub = {
  emits: ['click'],
  template: '<button type="button" @click="$emit(\'click\', $event)"><slot /></button>'
}

const InputStub = {
  props: ['modelValue'],
  emits: ['update:modelValue', 'input'],
  template: `
    <textarea
      :value="modelValue"
      @input="$emit('update:modelValue', $event.target.value); $emit('input', $event.target.value)"
    />
  `
}

const Passthrough = {
  template: '<div><slot name="extra" /><slot name="title" /><slot /></div>'
}

const EvidenceCardStub = {
  name: 'EvidenceCard',
  props: ['node', 'active'],
  emits: ['mouseenter', 'mouseleave'],
  template: `
    <article
      class="evidence-card-stub"
      :data-node-id="node.nodeId"
      :data-provenance="node.provenance"
      @mouseenter="$emit('mouseenter')"
      @mouseleave="$emit('mouseleave')"
    >
      {{ node.nodeId }} {{ node.provenance }}
    </article>
  `
}

const stubs = {
  'el-drawer': DrawerStub,
  'el-empty': Passthrough,
  'el-button': ButtonStub,
  'el-input': InputStub,
  'el-tag': {
    props: ['type'],
    template: '<span class="tag-stub" :data-type="type"><slot /></span>'
  },
  'el-tabs': Passthrough,
  'el-tab-pane': Passthrough,
  'el-timeline': Passthrough,
  'el-timeline-item': Passthrough,
  'el-icon': Passthrough,
  EvidenceCard: EvidenceCardStub,
  Compass: { template: '<span />' },
  Check: { template: '<span />' }
}

const alertRecord = {
  id: 7,
  alertId: 'alert-p4-7',
  symbol: 'BTC-USDT',
  alertType: 'ARBITRAGE_OPPORTUNITY',
  triggerTime: '2026-06-19T08:00:00',
  message: '价差扩大',
  metadata: {
    brief: {
      summary: '价差扩大 [brief:alert-p4-7:0:query_alerts]',
      historicalHitRate: { winRate: 0.61, avgReturn30m: 0.008 },
      isAdvisoryOnly: true,
      evidenceRefs: [
        {
          nodeId: 'brief:alert-p4-7:0:query_alerts',
          provenance: 'OBSERVED'
        }
      ]
    }
  }
}

const analysisData = {
  summary: '盘口证据 [depth-node] 支撑，合成节点 [synthetic-node] 只作降级参考。',
  model: 'DeepSeek-R1',
  latencyMs: 42,
  correlationId: 'trace-p4-7',
  nodes: [
    {
      nodeId: 'synthetic-node',
      nodeType: 'MODEL_PREDICTION',
      relevanceScore: 0.31,
      provenance: 'SYNTHETIC',
      createdAt: '2026-06-19T08:01:00',
      payload: { direction: 'UP', confidence: 0.66 }
    },
    {
      nodeId: 'depth-node',
      nodeType: 'ORDERBOOK_SNAPSHOT',
      relevanceScore: 0.92,
      provenance: 'OBSERVED',
      createdAt: '2026-06-19T08:00:30',
      payload: { bids: [[100, 2]], asks: [[101, 1]], observedAt: '2026-06-19T08:00:15Z' }
    },
    {
      nodeId: 'feature-node',
      nodeType: 'FEATURE',
      relevanceScore: 0.58,
      provenance: 'DERIVED',
      createdAt: '2026-06-19T08:00:45',
      payload: { spread: 0.12 }
    }
  ]
}

const mountDrawer = async (props = {}) => {
  const wrapper = shallowMount(WhyDrawer, {
    props: {
      modelValue: true,
      alertRecord,
      ...props
    },
    global: {
      stubs,
      directives: {
        loading: {}
      }
    }
  })
  await flushPromises()
  return wrapper
}

const deferred = () => {
  let resolve
  let reject
  const promise = new Promise((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

it('区分收集失败、空匹配与返回数据，不把缺失状态判为成功', async () => {
  cognitionApi.getWhyAnalysis.mockResolvedValue({
    data: {
      ...analysisData,
      collection_status: {
        CASE_HISTORY: 'UNAVAILABLE',
        KLINE_SNAPSHOT: 'RETURNED',
        FEATURE: 'EMPTY'
      }
    }
  })
  const wrapper = await mountDrawer()
  const status = wrapper.get('[data-testid="collection-status"]')
  expect(status.text()).toContain('来源不可用')
  expect(status.text()).toContain('查询完成，无匹配数据')
  expect(status.text()).toContain('已返回数据（待核验）')
  expect(status.text()).toContain('收集状态未知')
  expect(status.text()).toContain('6 路不可用或状态未知')
  wrapper.unmount()
})

beforeEach(() => {
  cognitionApi.getWhyAnalysis.mockResolvedValue({ data: analysisData })
  cognitionApi.trackKpiEvent.mockResolvedValue()
  cognitionApi.submitFeedback.mockResolvedValue()
  vi.spyOn(Date, 'now').mockReturnValue(new Date('2026-06-19T08:02:00').getTime())
})

afterEach(() => {
  vi.restoreAllMocks()
  cognitionApi.getWhyAnalysis.mockReset()
  cognitionApi.trackKpiEvent.mockReset()
  cognitionApi.submitFeedback.mockReset()
  elementPlus.ElMessage.success.mockReset()
  elementPlus.ElMessage.error.mockReset()
  elementPlus.ElMessage.warning.mockReset()
  elementPlus.ElMessage.mockReset()
})

describe('WhyDrawer evidence decision loop', () => {
  it('drills into the historical case symbol and event time, not the current alert', async () => {
    const wrapper = await mountDrawer()
    wrapper.vm.triggerGlobalDrilldown({
      nodeId: 'eth-history',
      nodeType: 'CASE_HISTORY',
      createdAt: '2026-09-19T12:00:00Z',
      payload: JSON.stringify({ symbol: 'ETH-USDT', trigger_time: '2026-09-18T10:00:00' })
    })
    expect(wrapper.emitted('focus-market-event')?.[0]?.[0]).toMatchObject({
      symbol: 'ETH-USDT',
      timestamp: Date.parse('2026-09-18T10:00:00Z'),
      nodeId: 'eth-history'
    })
    wrapper.unmount()
  })

  it.each([{}, { symbol: 'ETH-USDT' }, { trigger_time: '2026-09-18T10:00:00Z' }])(
    'does not invent coordinates for an incomplete historical case %j',
    async (payload) => {
      const wrapper = await mountDrawer()
      wrapper.vm.triggerGlobalDrilldown({ nodeId: 'case', nodeType: 'CASE_HISTORY', payload })
      expect(wrapper.emitted('focus-market-event')).toBeUndefined()
      expect(elementPlus.ElMessage.warning).toHaveBeenCalled()
      wrapper.unmount()
    }
  )
  it('orders business times, leaves unknown times last, and does not claim causality', async () => {
    cognitionApi.getWhyAnalysis.mockResolvedValue({
      data: {
        ...analysisData,
        nodes: [
          {
            nodeId: 'unknown',
            nodeType: 'FEATURE',
            createdAt: '2020-01-01T00:00:00Z',
            payload: {}
          },
          {
            nodeId: 'later',
            nodeType: 'MODEL_PREDICTION',
            createdAt: '2020-01-01T00:00:00Z',
            payload: { ts: '2026-09-18T11:00:00Z' }
          },
          {
            nodeId: 'earlier',
            nodeType: 'CASE_HISTORY',
            createdAt: '2026-09-19T00:00:00Z',
            payload: { trigger_time: '2026-09-18T10:00:00Z' }
          }
        ]
      }
    })
    const wrapper = await mountDrawer()
    expect(wrapper.vm.timelineNodes.map((node) => node.nodeId)).toEqual([
      'earlier',
      'later',
      'unknown'
    ])
    expect(wrapper.vm.formatEvidenceTime(wrapper.vm.timelineNodes[2].evidenceTime)).toBe(
      '业务时间未知'
    )
    expect(wrapper.text()).toContain('证据业务时间')
    expect(wrapper.text()).not.toContain('因果时间轴')
    wrapper.unmount()
  })
  it.each([
    [0.23, '0.2300'],
    [0, '0.0000'],
    [undefined, '相似度未知']
  ])('uses case payload similarity %s in the timeline', async (similarity, expected) => {
    cognitionApi.getWhyAnalysis.mockResolvedValue({
      data: {
        ...analysisData,
        nodes: [
          {
            nodeId: 'case-1',
            nodeType: 'CASE_HISTORY',
            relevanceScore: 0.7,
            provenance: 'DERIVED',
            payload: { similarity, post_return_30m: 0.02 }
          }
        ]
      }
    })
    const wrapper = await mountDrawer()
    expect(wrapper.text()).toContain(expected)
    expect(wrapper.text()).not.toContain('余弦相似度')
    expect(wrapper.text()).toContain('事后 30min 浮动 +2.00%')
    expect(wrapper.text()).not.toContain('相似度 70%')
    wrapper.unmount()
  })

  it('uses the same model contract in the timeline summary as the evidence card', async () => {
    cognitionApi.getWhyAnalysis.mockResolvedValue({
      data: {
        ...analysisData,
        nodes: [
          {
            nodeId: 'model-1',
            nodeType: 'MODEL_PREDICTION',
            relevanceScore: 0.7,
            provenance: 'DERIVED',
            payload: JSON.stringify(modelPrediction)
          }
        ]
      }
    })
    const wrapper = await mountDrawer()
    expect(wrapper.text()).toContain('linear-candidate；观望 (HOLD)；记录分数 0.000000')
    expect(wrapper.text()).toContain('分数语义未声明')
    expect(wrapper.text()).not.toContain('置信度 50%')
    wrapper.unmount()
  })
  it.each(['resolve', 'reject'])(
    'ignores stale analysis %s while the next alert loads',
    async (outcome) => {
      const old = deferred()
      const current = deferred()
      cognitionApi.getWhyAnalysis
        .mockReturnValueOnce(old.promise)
        .mockReturnValueOnce(current.promise)
      const wrapper = await mountDrawer()
      await wrapper.setProps({ alertRecord: { ...alertRecord, id: 8, symbol: 'ETH-USDT' } })
      old[outcome](outcome === 'resolve' ? { data: analysisData } : new Error('old failure'))
      await flushPromises()
      expect(wrapper.vm.loading).toBe(true)
      expect(wrapper.vm.analysisData).toBeNull()
      expect(wrapper.vm.errorMsg).toBe('')
      current.resolve({ data: { ...analysisData, summary: 'current report' } })
      await flushPromises()
      expect(wrapper.text()).toContain('current report')
      expect(wrapper.vm.loading).toBe(false)
      wrapper.unmount()
    }
  )

  it('invalidates a closed request and loads once on simultaneous reopen and alert change', async () => {
    const old = deferred()
    cognitionApi.getWhyAnalysis.mockReturnValueOnce(old.promise)
    const wrapper = await mountDrawer()
    await wrapper.setProps({ modelValue: false })
    old.resolve({ data: analysisData })
    await flushPromises()
    expect(wrapper.vm.analysisData).toBeNull()
    expect(wrapper.vm.loading).toBe(false)
    await wrapper.setProps({ modelValue: true, alertRecord: { ...alertRecord, id: 8 } })
    await flushPromises()
    expect(cognitionApi.getWhyAnalysis.mock.calls).toEqual([[7], [8]])
    wrapper.unmount()
  })

  it('keeps feedback audit tied to the submitted alert without marking the next alert submitted', async () => {
    const pending = deferred()
    cognitionApi.submitFeedback.mockReturnValueOnce(pending.promise)
    const wrapper = await mountDrawer()
    await wrapper.findAll('.verdict-btn')[0].trigger('click')
    await wrapper.find('.feedback-submit-row button').trigger('click')
    await wrapper.setProps({
      alertRecord: { ...alertRecord, id: 8, alertId: 'alert-8', symbol: 'ETH-USDT' }
    })
    await flushPromises()
    pending.resolve()
    await flushPromises()
    expect(wrapper.vm.feedbackSubmitted).toBe(false)
    expect(wrapper.vm.verdict).toBe('')
    expect(elementPlus.ElMessage.success).not.toHaveBeenCalled()
    const event = cognitionApi.trackKpiEvent.mock.calls.find(
      ([event]) => event.eventType === 'alert_action'
    )[0]
    expect(event).toMatchObject({ alertId: 'alert-p4-7', symbol: 'BTC-USDT' })
    expect(JSON.parse(event.extra)).toMatchObject({
      verdict: 'ACCEPT',
      decisionTraceId: 'alert:alert-p4-7'
    })
    wrapper.unmount()
  })

  it('does not write analysis after unmount', async () => {
    const pending = deferred()
    cognitionApi.getWhyAnalysis.mockReturnValueOnce(pending.promise)
    const wrapper = await mountDrawer()
    const state = wrapper.vm
    wrapper.unmount()
    pending.resolve({ data: analysisData })
    await flushPromises()
    expect(state.analysisData).toBeNull()
  })

  it('renders brief context and ordered evidence cards with provenance', async () => {
    const wrapper = await mountDrawer()

    expect(wrapper.text()).toContain('价差扩大')
    expect(wrapper.text()).toContain('命中率 61.0%')
    expect(wrapper.text()).toContain('30m 0.80%')
    expect(wrapper.text()).toContain('只读建议')

    const cards = wrapper.findAll('.evidence-card-stub')
    expect(cards.map((card) => card.attributes('data-node-id'))).toEqual([
      'depth-node',
      'feature-node',
      'synthetic-node'
    ])
    expect(cards[2].attributes('data-provenance')).toBe('SYNTHETIC')
  })

  it('renders normalized provenance warnings from alert brief evidence refs', async () => {
    const wrapper = await mountDrawer({
      alertRecord: {
        ...alertRecord,
        metadata: {
          brief: {
            ...alertRecord.metadata.brief,
            evidenceRefs: [
              {
                nodeId: 'brief:alert-p4-7:0:query_alerts',
                provenance: 'DERIVED',
                originalProvenance: 'UNDECLARED',
                provenanceWarning: 'INVALID_PROVENANCE_NORMALIZED'
              }
            ]
          }
        }
      }
    })

    expect(wrapper.text()).toContain('来源标记已规范化')
    expect(wrapper.text()).toContain('UNDECLARED')
    expect(wrapper.text()).toContain('DERIVED')
  })

  it('submits feedback with evidence audit context for decision-quality replay', async () => {
    const wrapper = await mountDrawer()

    await wrapper.findAll('.verdict-btn')[0].trigger('click')
    await wrapper.find('textarea').setValue('证据充分，接纳只读建议')
    await wrapper.find('.feedback-submit-row button').trigger('click')
    await flushPromises()

    expect(cognitionApi.submitFeedback).toHaveBeenCalledWith(
      expect.objectContaining({
        alertId: 'alert-p4-7',
        symbol: 'BTC-USDT',
        decisionAction: 'ACCEPT',
        userFeedback: '证据充分，接纳只读建议'
      })
    )

    const actionEvent = cognitionApi.trackKpiEvent.mock.calls.find(
      ([payload]) => payload.eventType === 'alert_action' && payload.extra
    )?.[0]
    expect(actionEvent).toBeTruthy()
    const extra = JSON.parse(actionEvent.extra)
    expect(extra).toMatchObject({
      verdict: 'ACCEPT',
      hasRationale: true,
      traceId: 'trace-p4-7',
      decisionTraceId: 'alert:alert-p4-7',
      decisionTriggerTimestamp: Date.parse(alertRecord.triggerTime),
      evidenceCount: 3,
      observedEvidenceCount: 1,
      derivedEvidenceCount: 1,
      syntheticEvidenceCount: 1
    })
    expect(extra.nodeIds).toEqual(['depth-node', 'feature-node', 'synthetic-node'])
    expect(extra.briefEvidenceNodeIds).toEqual(['brief:alert-p4-7:0:query_alerts'])
  })

  it('emits and tracks evidence drilldown with the selected node audit context', async () => {
    const wrapper = await mountDrawer()

    await wrapper.find('.drilldown-btn').trigger('click')

    expect(wrapper.emitted('focus-market-event')?.[0]?.[0]).toMatchObject({
      symbol: 'BTC-USDT',
      nodeId: 'depth-node',
      nodeType: 'ORDERBOOK_SNAPSHOT'
    })

    const drilldownEvent = cognitionApi.trackKpiEvent.mock.calls.find(
      ([payload]) => payload.eventType === 'evidence_drilldown'
    )?.[0]
    expect(drilldownEvent).toMatchObject({
      alertId: 7,
      symbol: 'BTC-USDT'
    })
    expect(JSON.parse(drilldownEvent.extra)).toMatchObject({
      nodeId: 'depth-node',
      nodeType: 'ORDERBOOK_SNAPSHOT',
      provenance: 'OBSERVED',
      traceId: 'trace-p4-7',
      decisionTraceId: 'alert:alert-p4-7',
      decisionTriggerTimestamp: Date.parse(alertRecord.triggerTime)
    })

    expect(wrapper.find('.evidence-card-wrapper').attributes('role')).toBeUndefined()
  })

  it('continues into chat with the alert, trace, and ordered evidence context', async () => {
    const wrapper = await mountDrawer()

    await wrapper.find('.continue-chat-btn').trigger('click')

    expect(wrapper.emitted('continue-chat')?.[0]?.[0]).toMatchObject({
      alertId: 'alert-p4-7',
      symbol: 'BTC-USDT',
      traceId: 'trace-p4-7',
      evidenceNodeIds: ['depth-node', 'feature-node', 'synthetic-node'],
      contextLabel: '来自智能追因 · BTC-USDT · Trace trace-p4-7'
    })
    expect(wrapper.emitted('continue-chat')[0][0].message).toContain(
      '证据节点：depth-node、feature-node、synthetic-node'
    )
  })

  it('tracks passive drawer close as view duration instead of decision feedback', async () => {
    const wrapper = await mountDrawer({ modelValue: false })
    await wrapper.setProps({ modelValue: true })
    await flushPromises()
    const openEvent = cognitionApi.trackKpiEvent.mock.calls.find(
      ([payload]) => payload.eventType === 'alert_view'
    )?.[0]
    expect(openEvent).toMatchObject({
      alertId: 7,
      symbol: 'BTC-USDT'
    })
    expect(JSON.parse(openEvent.extra)).toMatchObject({
      interaction: 'DRAWER_OPEN',
      traceId: null,
      decisionTraceId: 'alert:alert-p4-7',
      decisionTriggerTimestamp: Date.parse(alertRecord.triggerTime)
    })
    cognitionApi.trackKpiEvent.mockClear()

    await wrapper.setProps({ modelValue: false })
    await flushPromises()

    expect(
      cognitionApi.trackKpiEvent.mock.calls.some(
        ([payload]) => payload.eventType === 'alert_action'
      )
    ).toBe(false)

    const closeEvent = cognitionApi.trackKpiEvent.mock.calls.find(
      ([payload]) => payload.eventType === 'alert_view_duration'
    )?.[0]
    expect(closeEvent).toMatchObject({
      alertId: 7,
      symbol: 'BTC-USDT',
      latencyMs: 0
    })
    expect(JSON.parse(closeEvent.extra)).toMatchObject({
      interaction: 'DRAWER_CLOSE',
      hasVerdict: false,
      traceId: 'trace-p4-7',
      decisionTraceId: 'alert:alert-p4-7',
      decisionTriggerTimestamp: Date.parse(alertRecord.triggerTime)
    })
  })
})
