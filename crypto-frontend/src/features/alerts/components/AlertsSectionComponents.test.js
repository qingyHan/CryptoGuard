import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import AlertsDetailDialog from './AlertsDetailDialog.vue'
import AlertsManagementCard from './AlertsManagementCard.vue'
import AlertsStatsBar from './AlertsStatsBar.vue'

const Passthrough = {
  template: '<div><slot name="header" /><slot /><slot name="default" /></div>'
}

const ButtonStub = {
  emits: ['click'],
  template: '<button type="button" @click="$emit(\'click\')"><slot /></button>'
}

const stubs = {
  'el-button': ButtonStub,
  'el-card': Passthrough,
  'el-dialog': Passthrough,
  'el-form': Passthrough,
  'el-form-item': Passthrough,
  'el-icon': Passthrough,
  'el-descriptions': Passthrough,
  'el-descriptions-item': Passthrough,
  'el-option': { template: '<option />' },
  'el-pagination': Passthrough,
  'el-select': Passthrough,
  'el-table': Passthrough,
  'el-table-column': { template: '<div />' },
  'el-tag': Passthrough,
  Delete: { template: '<span />' },
  Refresh: { template: '<span />' },
  RealtimeStatusCard: { template: '<section>预警监控</section>' },
  ProvenanceBadge: {
    props: ['value'],
    template: '<span class="provenance-badge">{{ value }}</span>'
  },
  SymbolSelector: { template: '<div />' }
}

it('discloses composite alert provenance and does not turn missing quality into zero', () => {
  const wrapper = shallowMount(AlertsDetailDialog, {
    props: {
      modelValue: true,
      alert: { symbol: 'BTC-USDT', sourceExchange: 'composite', dqScore: null }
    },
    global: { stubs }
  })
  expect(wrapper.text()).toContain('跨交易所复合市场')
  expect(wrapper.text()).toContain('不代表单一交易所可执行报价')
  expect(wrapper.text()).toContain('未提供')
  expect(wrapper.text()).not.toContain('$0.00')
})

describe('Alerts section components', () => {
  it('renders realtime stats for the alerts workspace', () => {
    const wrapper = shallowMount(AlertsStatsBar, {
      props: {
        wsConnected: true,
        pagination: { total: 12 },
        pageCount: 10,
        unreadCount: 3,
        todayAlerts: 5,
        lifecycleCounts: { OPEN: 2 },
        suppressedCount: 4,
        severityCounts: { CRITICAL: 1, HIGH: 2, MEDIUM: 3, LOW: 4 }
      },
      global: { stubs }
    })

    expect(wrapper.text()).toContain('筛选总数')
    expect(wrapper.text()).toContain('本页未读')
    expect(wrapper.text()).toContain('10')
    expect(wrapper.text()).toContain('12')
    expect(wrapper.text()).toContain('未读')
    expect(wrapper.text()).toContain('严重 1')
  })

  it('emits management actions from the alerts card shell', async () => {
    const wrapper = shallowMount(AlertsManagementCard, {
      props: {
        submittedQuery: {
          symbol: 'ETH-USDT',
          alertType: '',
          severity: '',
          isRead: false,
          lifecycleStatus: ''
        },
        hasPendingFilters: true,
        queryForm: {
          symbol: 'BTC-USDT',
          alertType: '',
          severity: '',
          isRead: '',
          lifecycleStatus: ''
        },
        selectedAlerts: [{ id: 1 }],
        loading: false,
        alertList: [],
        pagination: { page: 1, size: 20, total: 1 },
        hasActiveFilters: true
      },
      global: { stubs }
    })

    const buttons = wrapper.findAll('button')
    expect(wrapper.text()).toContain('条件已修改，点击查询生效')
    expect(wrapper.find('.active-filters').text()).toContain('ETH-USDT')
    expect(wrapper.find('.active-filters').text()).not.toContain('BTC-USDT')
    expect(wrapper.find('.active-filters').text()).toContain('未读')
    wrapper.vm.clearFilter('symbol')
    expect(wrapper.emitted('clear-filter')).toEqual([['symbol']])
    expect(wrapper.props('queryForm').symbol).toBe('BTC-USDT')
    await buttons[0].trigger('click')
    await buttons[1].trigger('click')
    await buttons[2].trigger('click')
    await buttons[3].trigger('click')

    expect(wrapper.emitted('mark-all-read')).toHaveLength(1)
    expect(wrapper.emitted('batch-delete')).toHaveLength(1)
    expect(wrapper.emitted('clean-expired')).toHaveLength(1)
    expect(wrapper.emitted('load-alerts')).toHaveLength(1)
  })

  it(' row dropdown emits view-chart / start-chat with the row', () => {
    const wrapper = shallowMount(AlertsManagementCard, {
      props: {
        submittedQuery: {
          symbol: '',
          alertType: '',
          severity: '',
          isRead: '',
          lifecycleStatus: ''
        },
        queryForm: { symbol: '', alertType: '', severity: '', isRead: '', lifecycleStatus: '' },
        selectedAlerts: [],
        loading: false,
        alertList: [],
        pagination: { page: 1, size: 20, total: 0 },
        hasActiveFilters: false
      },
      global: { stubs }
    })

    const row = { id: 7, symbol: 'ETH-USDT', alertId: 'a-7', triggerTime: 1717000000000 }
    wrapper.vm.handleRowCommand('view-chart', row)
    wrapper.vm.handleRowCommand('start-chat', row)

    expect(wrapper.emitted('view-chart')[0][0]).toEqual(row)
    expect(wrapper.emitted('start-chat')[0][0]).toEqual(row)
  })

  it('renders generated alert brief from metadata', () => {
    const wrapper = shallowMount(AlertsDetailDialog, {
      props: {
        modelValue: true,
        alert: {
          id: 1,
          alertId: 'alert-brief-1',
          symbol: 'BTC-USDT',
          alertType: 'ARBITRAGE_OPPORTUNITY',
          severity: 'HIGH',
          currentPrice: 60000,
          triggerTime: 1781275841000,
          message: 'unit alert',
          metadata: {
            brief: {
              summary: '价差扩大 [brief:alert-brief-1:0:query_alerts]。',
              recommendation: '建议人工复核，不执行交易。',
              historicalHitRate: { sampleCount: 42, winRate: 0.61, avgReturn30m: 0.008 },
              evidenceRefs: [
                {
                  nodeId: 'brief:alert-brief-1:0:query_alerts',
                  type: 'query_alerts',
                  toolName: 'query_alerts',
                  source: 'java-internal-alerts',
                  provenance: 'OBSERVED'
                }
              ],
              isAdvisoryOnly: true
            }
          }
        }
      },
      global: { stubs }
    })

    expect(wrapper.text()).toContain('自动简报')
    expect(wrapper.text()).toContain('价差扩大')
    expect(wrapper.text()).toContain('历史命中率')
    expect(wrapper.text()).toContain('61.0%')
    expect(wrapper.text()).toContain('0.80%')
  })

  it('renders alert brief evidence refs and downgrades synthetic provenance', () => {
    const wrapper = shallowMount(AlertsDetailDialog, {
      props: {
        modelValue: true,
        alert: {
          id: 1,
          alertId: 'alert-brief-1',
          symbol: 'BTC-USDT',
          alertType: 'ARBITRAGE_OPPORTUNITY',
          severity: 'HIGH',
          currentPrice: 60000,
          triggerTime: 1781275841000,
          message: 'unit alert',
          metadata: {
            brief: {
              summary: '价差扩大 [brief:alert-brief-1:0:query_alerts]。',
              recommendation: '建议人工复核，不执行交易。',
              evidenceRefs: [
                {
                  nodeId: 'brief:alert-brief-1:0:query_alerts',
                  type: 'query_alerts',
                  toolName: 'query_alerts',
                  source: 'java-internal-alerts',
                  provenance: 'OBSERVED',
                  observedAt: 1781275860000
                },
                {
                  nodeId: 'brief:alert-brief-1:1:agent_response',
                  type: 'agent_response',
                  toolName: 'agent_response',
                  source: 'agent-orchestrator',
                  provenance: 'SYNTHETIC',
                  observedAt: 1781275861000
                }
              ],
              isAdvisoryOnly: true
            }
          }
        }
      },
      global: { stubs }
    })

    const text = wrapper.text()
    expect(text).toContain('证据来源')
    expect(text).toContain('brief:alert-brief-1:0:query_alerts')
    expect(text).toContain('query_alerts · java-internal-alerts')
    expect(text).toContain('OBSERVED')
    expect(text).toContain('SYNTHETIC')
    expect(text).toContain('合成证据，仅作降级参考')
  })

  it('renders alert brief evidence provenance normalization warning', () => {
    const wrapper = shallowMount(AlertsDetailDialog, {
      props: {
        modelValue: true,
        alert: {
          id: 1,
          alertId: 'alert-brief-1',
          symbol: 'BTC-USDT',
          alertType: 'ARBITRAGE_OPPORTUNITY',
          severity: 'HIGH',
          currentPrice: 60000,
          triggerTime: 1781275841000,
          message: 'unit alert',
          metadata: {
            brief: {
              summary: '价差扩大 [brief:alert-brief-1:0:query_alerts]。',
              recommendation: '建议人工复核，不执行交易。',
              evidenceRefs: [
                {
                  nodeId: 'brief:alert-brief-1:0:query_alerts',
                  type: 'query_alerts',
                  toolName: 'query_alerts',
                  source: 'java-internal-alerts',
                  provenance: 'DERIVED',
                  originalProvenance: 'UNDECLARED',
                  provenanceWarning: 'INVALID_PROVENANCE_NORMALIZED'
                }
              ],
              isAdvisoryOnly: true
            }
          }
        }
      },
      global: { stubs }
    })

    const text = wrapper.text()
    expect(text).toContain('DERIVED')
    expect(text).toContain('来源标记已规范化')
    expect(text).toContain('UNDECLARED')
  })

  it('renders ungrounded alert brief as evidence unavailable', () => {
    const wrapper = shallowMount(AlertsDetailDialog, {
      props: {
        modelValue: true,
        alert: {
          id: 1,
          alertId: 'alert-brief-1',
          symbol: 'BTC-USDT',
          alertType: 'ARBITRAGE_OPPORTUNITY',
          severity: 'HIGH',
          metadata: {
            brief: {
              summary: '项目内证据不足 [brief:alert-brief-1:0:evidence_unavailable]。',
              recommendation: '仅供人工复核；系统保持只读分析状态。',
              grounded: false,
              evidenceCount: 0,
              dataMissingReason: 'project_evidence_unavailable',
              evidenceRefs: [
                {
                  nodeId: 'brief:alert-brief-1:0:evidence_unavailable',
                  type: 'evidence_unavailable',
                  source: 'agent-orchestrator',
                  provenance: 'DERIVED'
                }
              ],
              isAdvisoryOnly: true
            }
          }
        }
      },
      global: { stubs }
    })

    const text = wrapper.text()
    expect(text).toContain('项目证据不可用')
    expect(text).toContain('工具取证失败')
    expect(text).toContain('审计锚点')
  })
})
