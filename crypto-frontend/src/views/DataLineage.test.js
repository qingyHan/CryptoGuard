import { describe, expect, it, vi, beforeEach } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import DataLineage from '@/features/data-lineage/DataLineageWorkspace.vue'

const dataLineageApi = vi.hoisted(() => ({
  getLineageLinks: vi.fn(),
  getLineageNodes: vi.fn()
}))

const devLog = vi.hoisted(() => ({ devError: vi.fn() }))

vi.mock('@/api/dataLineage', () => dataLineageApi)
vi.mock('@/utils/devLog', () => devLog)

vi.mock('vue-echarts', () => ({
  default: {
    name: 'VChart',
    template: '<div class="echarts-stub"></div>'
  }
}))

const makeComponent = (name) => ({
  name,
  template:
    '<div><slot name="header" /><slot name="meta" /><slot name="actions" /><slot /><slot name="prefix" /><slot name="footer" /></div>'
})

describe('DataLineage', () => {
  beforeEach(() => {
    dataLineageApi.getLineageLinks.mockReset()
    dataLineageApi.getLineageNodes.mockReset()
    devLog.devError.mockReset()
  })

  it('renders runtime summary and risk chips from lineage node statuses', async () => {
    dataLineageApi.getLineageNodes.mockResolvedValue([
      { name: 'crypto-trades (raw)', category: 'ods', layer: 1, status: 'RUNNING' },
      { name: 'dws_kline_1m', category: 'dws', layer: 3, status: 'DEGRADED' },
      { name: 'WebSocket Push', category: 'api', layer: 5, status: 'STALE' }
    ])
    dataLineageApi.getLineageLinks.mockResolvedValue([
      { source: 'crypto-trades (raw)', target: 'dws_kline_1m', status: 'DEGRADED' }
    ])

    const wrapper = shallowMount(DataLineage, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
          'el-card': makeComponent('ElCard'),
          'el-button': makeComponent('ElButton'),
          'el-button-group': makeComponent('ElButtonGroup')
        },
        directives: {
          loading: () => {}
        }
      }
    })

    await flushPromises()

    expect(wrapper.text()).toContain('节点')
    expect(wrapper.text()).toContain('风险')
    expect(wrapper.text()).toContain('dws_kline_1m · 退化')
    expect(wrapper.text()).toContain('WebSocket Push · 数据滞后')
    expect(wrapper.vm.lineageSummary).toEqual({ total: 3, healthy: 1, degraded: 1, risky: 1 })
    expect(wrapper.find('.echarts-stub').exists() || wrapper.find('v-chart-stub').exists()).toBe(
      true
    )
  })

  it('keeps node status visible when lineage links fail', async () => {
    const error = new Error('links unavailable')
    dataLineageApi.getLineageNodes.mockResolvedValue([
      { name: 'ods_trade', category: 'ods', layer: 1, status: 'RUNNING' }
    ])
    dataLineageApi.getLineageLinks.mockRejectedValue(error)

    const wrapper = shallowMount(DataLineage, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
          'el-card': makeComponent('ElCard'),
          'el-button': makeComponent('ElButton')
        },
        directives: { loading: () => {} }
      }
    })
    await flushPromises()

    expect(wrapper.vm.nodes).toHaveLength(1)
    expect(wrapper.vm.links).toEqual([])
    expect(wrapper.vm.loadWarning).toContain('仅展示节点运行状态')
    expect(devLog.devError).toHaveBeenCalledWith('加载数据血缘链路失败:', error)
  })

  it('escapes server-provided text before rendering chart tooltips', async () => {
    dataLineageApi.getLineageNodes.mockResolvedValue([
      { name: '<img src=x onerror=alert(1)>', category: 'api', layer: 1, status: 'RUNNING' }
    ])
    dataLineageApi.getLineageLinks.mockResolvedValue([])
    const wrapper = shallowMount(DataLineage, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
          'el-card': makeComponent('ElCard')
        },
        directives: { loading: () => {} }
      }
    })
    await flushPromises()

    const tooltip = wrapper.vm.graphOption.tooltip.formatter({
      dataType: 'node',
      data: wrapper.vm.graphData[0]
    })
    expect(tooltip).toContain('&lt;img')
    expect(tooltip).not.toContain('<img')
  })

  it('normalizes lineage links from either node IDs or backend node names', async () => {
    dataLineageApi.getLineageNodes.mockResolvedValue([
      { id: 'source-id', name: 'Binance', category: 'source', layer: 0, status: 'RUNNING' },
      { id: 'ods-id', name: 'ODS Trades', category: 'ods', layer: 1, status: 'RUNNING' }
    ])
    dataLineageApi.getLineageLinks.mockResolvedValue([
      { source: 'source-id', target: 'ODS Trades', status: 'RUNNING' }
    ])

    const wrapper = shallowMount(DataLineage, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
          'el-card': makeComponent('ElCard')
        },
        directives: { loading: () => {} }
      }
    })
    await flushPromises()

    expect(wrapper.vm.graphOption.animation).toBe(false)
    expect(wrapper.vm.graphOption.series[0].links[0]).toMatchObject({
      source: 'source-id',
      target: 'ods-id'
    })
    expect(wrapper.vm.sankeyOption.series[0].links[0]).toMatchObject({
      source: 'Binance',
      target: 'ODS Trades'
    })
  })
})
