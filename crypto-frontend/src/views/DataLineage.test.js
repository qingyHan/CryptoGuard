import { describe, expect, it, vi, beforeEach } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import DataLineage from '@/features/data-lineage/DataLineageWorkspace.vue'

const request = vi.hoisted(() => ({
  get: vi.fn()
}))

vi.mock('@/utils/request', () => ({
  default: request
}))

vi.mock('vue-echarts', () => ({
  default: {
    name: 'VChart',
    template: '<div class="echarts-stub"></div>'
  }
}))

const makeComponent = (name) => ({
  name,
  template: '<div><slot name="header" /><slot name="meta" /><slot name="actions" /><slot /><slot name="prefix" /><slot name="footer" /></div>'
})

describe('DataLineage', () => {
  beforeEach(() => {
    request.get.mockReset()
  })

  it('renders runtime summary and risk chips from lineage node statuses', async () => {
    request.get
      .mockResolvedValueOnce([
        { name: 'crypto-trades (raw)', category: 'ods', layer: 1, status: 'RUNNING' },
        { name: 'dws_kline_1m', category: 'dws', layer: 3, status: 'DEGRADED' },
        { name: 'WebSocket Push', category: 'api', layer: 5, status: 'STALE' }
      ])
      .mockResolvedValueOnce([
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
    expect(
      wrapper.find('.echarts-stub').exists() ||
      wrapper.find('v-chart-stub').exists()
    ).toBe(true)
  })
})
