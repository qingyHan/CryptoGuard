import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import Panel from './AlertNotificationRoutingPanel.vue'

const mountPanel = (state, data = {}) =>
  shallowMount(Panel, {
    props: { data, dataState: { state, retryable: ['error', 'degraded'].includes(state) } },
    global: {
      stubs: {
        'el-card': { template: '<section><slot name="header" /><slot /></section>' },
        'el-button': {
          props: ['disabled'],
          template: '<button :disabled="disabled"><slot /></button>'
        },
        'el-alert': { template: '<aside role="alert"><slot /></aside>' },
        'el-tag': { template: '<span><slot /></span>' },
        'el-table': { template: '<div class="table" />' }
      }
    }
  })

describe('notification overview interaction boundary', () => {
  it('hides restricted snapshots and retry actions even if old data is supplied', () => {
    const wrapper = mountPanel('permission-denied', {
      summary: { retryBacklog: 8, recentDelivered: 99 },
      subscriptions: ['SECRET']
    })
    expect(wrapper.text()).toContain('无权读取')
    expect(wrapper.text()).not.toContain('SECRET')
    expect(wrapper.find('.routing-grid').exists()).toBe(false)
    expect(wrapper.find('button').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('送达正常')
  })
  it('reloads an unavailable overview without emitting a delivery retry', async () => {
    const wrapper = mountPanel('error')
    expect(wrapper.text()).toContain('暂不可用')
    expect(wrapper.find('.routing-grid').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('未配置订阅')
    await wrapper.get('button').trigger('click')
    expect(wrapper.emitted('reload')).toHaveLength(1)
    expect(wrapper.emitted('retry')).toBeUndefined()
  })

  it('retains a labelled old snapshot but only reloads on degraded state', async () => {
    const wrapper = mountPanel('degraded', { summary: { recentDelivered: 7, retryBacklog: 3 } })
    expect(wrapper.text()).toContain('历史快照')
    expect(wrapper.get('.routing-grid').text()).toContain('7')
    await wrapper.get('button').trigger('click')
    expect(wrapper.emitted('reload')).toHaveLength(1)
    expect(wrapper.emitted('retry')).toBeUndefined()
  })

  it('keeps explicit notification retry available for a healthy backlog', async () => {
    const wrapper = mountPanel('success', { summary: { retryBacklog: 3 } })
    await wrapper.get('button').trigger('click')
    expect(wrapper.emitted('retry')).toHaveLength(1)
    expect(wrapper.emitted('reload')).toBeUndefined()
  })

  it('does not render invented zero statistics during initial loading', () => {
    const wrapper = mountPanel('loading')
    expect(wrapper.attributes('aria-busy')).toBe('true')
    expect(wrapper.text()).toContain('正在读取')
    expect(wrapper.find('.routing-grid').exists()).toBe(false)
  })
})
