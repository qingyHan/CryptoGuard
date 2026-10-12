import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import DashboardAssetMetricCard from './DashboardAssetMetricCard.vue'

describe('DashboardAssetMetricCard', () => {
  it('omits duplicate time for a current quote but keeps stale and missing-time warnings', async () => {
    const wrapper = mount(DashboardAssetMetricCard, {
      props: { variant: 'btc', icon: 'B', label: 'BTC', price: 100, observedAt: 1789820400000 }
    })
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
    await wrapper.setProps({ state: 'stale' })
    expect(wrapper.get('[role="status"]').text()).toContain('报价未更新')
    await wrapper.setProps({ state: 'success', observedAt: null })
    expect(wrapper.get('[role="status"]').text()).toBe('行情时间未知')
    await wrapper.setProps({ state: 'error' })
    expect(wrapper.get('[role="status"]').text()).toBe('数据不可用')
    wrapper.unmount()
  })
  it('distinguishes unknown from a valid zero change and clears previous values', async () => {
    const wrapper = mount(DashboardAssetMetricCard, {
      props: { variant: 'btc', icon: 'B', label: 'BTC', price: 100, change: 2 }
    })
    await wrapper.setProps({ change: 0 })
    expect(wrapper.text()).toContain('+0.00%')
    await wrapper.setProps({ price: null, change: null, state: 'empty' })
    expect(wrapper.text()).toContain('暂无数据')
    expect(wrapper.text()).not.toMatch(/\$|0\.00%/)
    expect(wrapper.find('.up').exists()).toBe(false)
    await wrapper.setProps({ price: 90, change: -1, state: 'success' })
    expect(wrapper.text()).toContain('-1.00%')
    expect(wrapper.text()).toContain('90.00')
  })
  it('renders positive asset metrics', () => {
    const wrapper = mount(DashboardAssetMetricCard, {
      props: {
        variant: 'btc',
        icon: 'B',
        label: 'BTC',
        price: 12345.67,
        change: 3.21
      }
    })

    expect(wrapper.text()).toContain('BTC')
    expect(wrapper.text()).toContain('12,345.67')
    expect(wrapper.text()).toContain('+3.21%')
    expect(wrapper.find('.up').exists()).toBe(true)
  })

  it('renders negative change state', () => {
    const wrapper = mount(DashboardAssetMetricCard, {
      props: {
        variant: 'eth',
        icon: 'E',
        label: 'ETH',
        price: 2345.12,
        change: -1.5
      }
    })

    expect(wrapper.text()).toContain('-1.50%')
    expect(wrapper.find('.down').exists()).toBe(true)
  })
})
