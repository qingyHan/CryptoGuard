import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import DashboardPriceChartCard from './DashboardPriceChartCard.vue'

const makeComponent = (name) => ({
  name,
  template: '<div><slot name="header" /><slot /></div>'
})

const stubs = {
  'el-row': makeComponent('ElRow'),
  'el-col': makeComponent('ElCol'),
  'el-card': makeComponent('ElCard'),
  'el-button-group': makeComponent('ElButtonGroup'),
  'el-button': {
    props: ['type'],
    emits: ['click'],
    template: '<button :data-type="type" @click="$emit(\'click\')"><slot /></button>'
  },
  SymbolSelector: {
    emits: ['update:modelValue', 'change', 'symbols-loaded'],
    template: `
      <button
        class="symbol-selector"
        @click="$emit('update:modelValue', 'ETH-USDT'); $emit('change'); $emit('symbols-loaded', ['BTC-USDT'])"
      />
    `
  },
  VChart: {
    props: ['option'],
    template: '<div class="chart" />'
  }
}

describe('DashboardPriceChartCard', () => {
  it('renders interval controls and emits interval changes', async () => {
    const wrapper = shallowMount(DashboardPriceChartCard, {
      props: {
        modelValue: 'BTC-USDT',
        priceInterval: '1m',
        chartOption: { series: [] }
      },
      global: { stubs }
    })

    expect(wrapper.text()).toContain('实时价格走势')
    expect(wrapper.text()).toContain('1分钟')
    expect(wrapper.text()).toContain('1天')

    await wrapper
      .findAll('button')
      .find((button) => button.text() === '5分钟')
      .trigger('click')

    expect(wrapper.emitted('interval-change')[0]).toEqual(['5m'])
  })

  it('forwards symbol selector updates and reload events', async () => {
    const wrapper = shallowMount(DashboardPriceChartCard, {
      props: {
        modelValue: 'BTC-USDT',
        priceInterval: '1m',
        chartOption: { series: [] }
      },
      global: { stubs }
    })

    await wrapper.find('.symbol-selector').trigger('click')

    expect(wrapper.emitted('update:modelValue')[0]).toEqual(['ETH-USDT'])
    expect(wrapper.emitted('reload')).toHaveLength(1)
    expect(wrapper.emitted('symbols-loaded')[0]).toEqual([['BTC-USDT']])
  })
})
