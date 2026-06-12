import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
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
  'el-form': Passthrough,
  'el-form-item': Passthrough,
  'el-icon': Passthrough,
  'el-option': { template: '<option />' },
  'el-pagination': Passthrough,
  'el-select': Passthrough,
  'el-table': Passthrough,
  'el-table-column': { template: '<div />' },
  'el-tag': Passthrough,
  Delete: { template: '<span />' },
  Refresh: { template: '<span />' },
  RealtimeStatusCard: { template: '<section>预警监控</section>' },
  SymbolSelector: { template: '<div />' }
}

describe('Alerts section components', () => {
  it('renders realtime stats for the alerts workspace', () => {
    const wrapper = shallowMount(AlertsStatsBar, {
      props: {
        wsConnected: true,
        pagination: { total: 12 },
        unreadCount: 3,
        todayAlerts: 5,
        lifecycleCounts: { OPEN: 2 },
        suppressedCount: 4,
        severityCounts: { CRITICAL: 1, HIGH: 2, MEDIUM: 3, LOW: 4 }
      },
      global: { stubs }
    })

    expect(wrapper.text()).toContain('总预警')
    expect(wrapper.text()).toContain('12')
    expect(wrapper.text()).toContain('未读')
    expect(wrapper.text()).toContain('严重 1')
  })

  it('emits management actions from the alerts card shell', async () => {
    const wrapper = shallowMount(AlertsManagementCard, {
      props: {
        queryForm: { symbol: 'BTC-USDT', alertType: '', severity: '', isRead: '', lifecycleStatus: '' },
        selectedAlerts: [{ id: 1 }],
        loading: false,
        alertList: [],
        pagination: { page: 1, size: 20, total: 1 },
        hasActiveFilters: true
      },
      global: { stubs }
    })

    const buttons = wrapper.findAll('button')
    await buttons[0].trigger('click')
    await buttons[1].trigger('click')
    await buttons[2].trigger('click')
    await buttons[3].trigger('click')

    expect(wrapper.emitted('mark-all-read')).toHaveLength(1)
    expect(wrapper.emitted('batch-delete')).toHaveLength(1)
    expect(wrapper.emitted('clean-expired')).toHaveLength(1)
    expect(wrapper.emitted('load-alerts')).toHaveLength(1)
  })

  it('[P1-6] row dropdown emits view-chart / start-chat with the row', () => {
    const wrapper = shallowMount(AlertsManagementCard, {
      props: {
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
})
