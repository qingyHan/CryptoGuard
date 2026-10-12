import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import DashboardOverviewStrip from './DashboardOverviewStrip.vue'

const makeComponent = (name) => ({
  name,
  template: '<div><slot /></div>'
})

const stubs = {
  'el-row': makeComponent('ElRow'),
  'el-col': makeComponent('ElCol'),
  'el-icon': makeComponent('ElIcon'),
  'el-tag': makeComponent('ElTag'),
  'el-tooltip': makeComponent('ElTooltip'),
  BellFilled: makeComponent('BellFilled'),
  Connection: makeComponent('Connection'),
  DashboardAssetMetricCard: {
    props: ['label', 'price', 'change'],
    template:
      '<div>{{ label }} {{ Number(price).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 }) }} {{ change >= 0 ? "+" : "" }}{{ Number(change || 0).toFixed(2) }}%</div>'
  },
  AnimatedNumber: {
    props: ['value', 'formatter'],
    template: '<span>{{ formatter(value) }}</span>'
  }
}

const baseProps = {
  coreData: {
    btcPrice: 12345.67,
    btcChange: 3.21,
    ethPrice: 2345.12,
    ethChange: -1.5,
    activeAlerts: 7,
    criticalAlerts: 2,
    highAlerts: 3,
    marketRequestDurationMs: 88
  },
  dataFlow: {
    throughput: 12,
    totalProcessed: 4321
  },
  serviceStatus: {
    kafka: 'healthy',
    flink: 'warning',
    api: 'error'
  },
  systemStatusType: 'warning',
  systemStatusText: '部分降级',
  currentDateTime: '05-02 19:10:00'
}

describe('DashboardOverviewStrip', () => {
  it('shows source and storage status without describing unknown checks as failures', () => {
    const wrapper = shallowMount(DashboardOverviewStrip, {
      props: { ...baseProps, serviceStatus: { ...baseProps.serviceStatus, sources: 'warning' } },
      global: { stubs }
    })
    expect(wrapper.find('[aria-label="行情源: 警告"]').exists()).toBe(true)
    expect(wrapper.find('[aria-label="ClickHouse: 待确认"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('ClickHouse：待确认')
    expect(wrapper.text()).not.toContain('采集异常')
  })

  it('renders core market, alert, system, and realtime metrics', () => {
    const wrapper = shallowMount(DashboardOverviewStrip, {
      props: baseProps,
      global: { stubs }
    })

    expect(wrapper.text()).toContain('12,345.67')
    expect(wrapper.text()).toContain('+3.21%')
    expect(wrapper.text()).toContain('2,345.12')
    expect(wrapper.text()).toContain('-1.50%')
    expect(wrapper.text()).toContain('严重:2')
    expect(wrapper.text()).toContain('高:3')
    expect(wrapper.text()).toContain('部分降级')
    expect(wrapper.text()).toContain('4,321')
    expect(wrapper.text()).toContain('88')
  })

  it('emits open-alerts when the alert card is clicked', async () => {
    const wrapper = shallowMount(DashboardOverviewStrip, {
      props: baseProps,
      global: { stubs }
    })

    await wrapper.find('.alert-card').trigger('click')

    expect(wrapper.emitted('open-alerts')).toHaveLength(1)
  })
})
