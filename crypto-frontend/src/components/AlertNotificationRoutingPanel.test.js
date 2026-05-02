import { shallowMount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import AlertNotificationRoutingPanel from './AlertNotificationRoutingPanel.vue'

const makeComponent = (name) => ({
  name,
  template: '<section><slot name="header" /><slot /></section>'
})

describe('AlertNotificationRoutingPanel', () => {
  it('should expose retry action when external delivery backlog exists', async () => {
    const wrapper = shallowMount(AlertNotificationRoutingPanel, {
      props: {
        data: {
          summary: {
            recentDelivered: 1,
            recentFailed: 1,
            retryBacklog: 1,
            externalAuditSkipped: 0
          },
          subscriptions: ['BTC-USDT'],
          channels: [
            { channel: 'WEBHOOK', enabled: true, status: 'READY' }
          ],
          quietHours: { active: false, startHourUtc: 22, endHourUtc: 7 },
          fatigue: { fatiguedSymbols: [] },
          rules: [
            { name: 'critical-webhook', enabled: true },
            { name: 'quiet-email', enabled: false }
          ],
          deliveries: []
        }
      },
      global: {
        stubs: {
          'el-card': makeComponent('ElCard'),
          'el-tag': makeComponent('ElTag'),
          'el-table': makeComponent('ElTable'),
          'el-table-column': true,
          'el-button': {
            template: '<button @click="$emit(\'click\')"><slot /></button>'
          }
        }
      }
    })

    expect(wrapper.text()).toContain('重试失败')
    expect(wrapper.text()).toContain('路由规则')
    expect(wrapper.text()).toContain('1 启用')
    await wrapper.find('button').trigger('click')
    expect(wrapper.emitted('retry')?.length).toBeGreaterThanOrEqual(1)
  })
})
