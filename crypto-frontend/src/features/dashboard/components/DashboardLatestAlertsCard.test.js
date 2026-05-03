import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import DashboardLatestAlertsCard from './DashboardLatestAlertsCard.vue'

const makeComponent = (name) => ({
  name,
  template: '<div><slot name="header" /><slot /></div>'
})

const makeStaticComponent = (name) => ({
  name,
  template: '<div />'
})

const stubs = {
  'el-row': makeComponent('ElRow'),
  'el-col': makeComponent('ElCol'),
  'el-card': makeComponent('ElCard'),
  'el-button': {
    template: '<button @click="$emit(\'click\')"><slot /></button>',
    emits: ['click']
  },
  'el-badge': makeComponent('ElBadge'),
  'el-table': makeComponent('ElTable'),
  'el-table-column': makeStaticComponent('ElTableColumn'),
  'el-tag': makeComponent('ElTag')
}

describe('DashboardLatestAlertsCard', () => {
  it('renders alert header and unread badge state', () => {
    const wrapper = shallowMount(DashboardLatestAlertsCard, {
      props: {
        unreadCount: 3,
        alerts: [
          {
            symbol: 'BTC-USDT',
            alertType: 'PRICE_SPIKE',
            severity: 'HIGH',
            currentPrice: 12345,
            triggerTime: '2026-05-02T10:00:00Z'
          }
        ]
      },
      global: { stubs }
    })

    expect(wrapper.text()).toContain('最新预警')
    expect(wrapper.find('.live-indicator').exists()).toBe(true)
  })

  it('emits open-alerts from the action button', async () => {
    const wrapper = shallowMount(DashboardLatestAlertsCard, {
      props: {
        unreadCount: 0,
        alerts: []
      },
      global: { stubs }
    })

    await wrapper.find('button').trigger('click')

    expect(wrapper.emitted('open-alerts')).toHaveLength(1)
  })
})
