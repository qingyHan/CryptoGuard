import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import AnalysisMarketContextSection from './AnalysisMarketContextSection.vue'

vi.mock('@/composables/useECharts', async () => {
  const { ref } = await import('vue')
  return { useECharts: () => ({ chartRef: ref(null), setOption: vi.fn() }) }
})

const container = { template: '<div><slot /><slot name="header" /></div>' }
const stubs = Object.fromEntries(
  [
    'el-row',
    'el-col',
    'el-card',
    'el-tag',
    'el-checkbox-group',
    'el-checkbox-button',
    'el-table',
    'el-table-column',
    'el-tooltip',
    'el-progress',
    'el-alert',
    'el-icon'
  ].map((name) => [name, container])
)

// Table scoped slots are outside this status test; a container cannot supply their row contract.
stubs['el-table'] = { template: '<div />' }

describe('analysis comparison status presentation', () => {
  it('distinguishes empty and forbidden data and keeps the chart node stable during loading', async () => {
    const wrapper = mount(AnalysisMarketContextSection, {
      props: {
        modelValue: ['BTC-USDT', 'ETH-USDT'],
        priceCompareStates: {
          'BTC-USDT': { state: 'empty' },
          'ETH-USDT': { state: 'permission-denied' }
        }
      },
      global: { stubs }
    })
    expect(wrapper.get('[role="status"]').text()).toContain('BTC-USDT：暂无行情')
    expect(wrapper.get('[role="status"]').text()).toContain('ETH-USDT：无访问权限')
    const chart = wrapper.get('.price-chart').element
    await wrapper.setProps({ priceCompareStates: { 'BTC-USDT': { state: 'loading' } } })
    expect(wrapper.get('.price-chart').attributes('aria-busy')).toBe('true')
    expect(wrapper.get('.price-chart').element).toBe(chart)
    await wrapper.setProps({ modelValue: [] })
    expect(wrapper.get('[role="status"]').text()).toBe('请选择需要对比的币种。')
    wrapper.unmount()
  })
})
