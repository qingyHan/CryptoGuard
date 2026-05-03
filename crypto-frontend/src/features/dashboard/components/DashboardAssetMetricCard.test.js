import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import DashboardAssetMetricCard from './DashboardAssetMetricCard.vue'

describe('DashboardAssetMetricCard', () => {
  it('renders positive asset metrics', () => {
    const wrapper = shallowMount(DashboardAssetMetricCard, {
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
    const wrapper = shallowMount(DashboardAssetMetricCard, {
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
