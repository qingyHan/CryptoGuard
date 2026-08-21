import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import RealtimeStatusCard from './RealtimeStatusCard.vue'

describe('RealtimeStatusCard', () => {
  it('renders live status when the stream is active', () => {
    const wrapper = mount(RealtimeStatusCard, {
      props: {
        active: true,
        connected: true,
        title: '行情链路'
      }
    })

    expect(wrapper.text()).toContain('行情链路')
    expect(wrapper.text()).toContain('LIVE')
    expect(wrapper.classes()).toContain('live')
    expect(wrapper.attributes('aria-label')).toBe('行情链路: LIVE')
  })

  it('renders standby status when the socket is connected without active subscriptions', () => {
    const wrapper = mount(RealtimeStatusCard, {
      props: {
        connected: true,
        standbyLabel: 'WAITING',
        showMeta: true,
        standbyMeta: '等待订阅'
      }
    })

    expect(wrapper.text()).toContain('WAITING')
    expect(wrapper.text()).toContain('等待订阅')
    expect(wrapper.classes()).toContain('standby')
  })

  it('prioritizes reconnecting over connected state', () => {
    const wrapper = mount(RealtimeStatusCard, {
      props: {
        active: true,
        connected: true,
        reconnecting: true
      }
    })

    expect(wrapper.text()).toContain('RECONNECT')
    expect(wrapper.classes()).toContain('reconnecting')
  })

  it('renders disconnected state as offline rather than live', () => {
    const wrapper = mount(RealtimeStatusCard, {
      props: {
        active: false,
        connected: false
      }
    })

    expect(wrapper.text()).toContain('OFFLINE')
    expect(wrapper.classes()).toContain('offline')
    expect(wrapper.classes()).not.toContain('live')
    expect(wrapper.attributes('aria-label')).toBe('实时链路: OFFLINE')
  })
})
