import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import ChatSessionList from './ChatSessionList.vue'

const ButtonStub = {
  props: ['icon'],
  emits: ['click'],
  template: '<button type="button" @click="$emit(\'click\', $event)"><slot /></button>'
}

const stubs = {
  'el-button': ButtonStub,
  'el-scrollbar': { template: '<div><slot /></div>' },
  'el-icon': { template: '<i><slot /></i>' },
  ChatLineRound: { template: '<span />' }
}

const sessions = [
  {
    sessionId: 'session-active',
    title: 'BTC 诊断',
    symbol: 'BTC-USDT',
    messageCount: 2,
    updatedAt: '2026-06-18T00:00:00'
  },
  {
    sessionId: 'session-fallback',
    createdAt: 'bad-date'
  }
]

const mountList = (props = {}) =>
  shallowMount(ChatSessionList, {
    props: {
      sessions,
      activeSessionId: 'session-active',
      ...props
    },
    global: { stubs }
  })

describe('ChatSessionList', () => {
  it('renders sessions, metadata and active state', () => {
    const wrapper = mountList()

    const items = wrapper.findAll('.session-item')
    expect(items).toHaveLength(2)
    expect(items[0].classes()).toContain('is-active')
    expect(items[0].text()).toContain('BTC 诊断')
    expect(items[0].text()).toContain('BTC-USDT')
    expect(items[0].text()).toContain('2 条')
    expect(items[0].text()).toContain('06-18 00:00')
    expect(items[1].text()).toContain('BTC-USDT')
    expect(items[1].text()).toContain('—')
  })

  it('emits create, select and delete events with session ids', async () => {
    const wrapper = mountList()

    await wrapper.find('.new-session-btn').trigger('click')
    await wrapper.findAll('.session-select-button')[1].trigger('click')
    await wrapper.findAll('.delete-session-btn')[0].trigger('click')

    expect(wrapper.emitted('create')).toHaveLength(1)
    expect(wrapper.emitted('select')[0]).toEqual(['session-fallback'])
    expect(wrapper.emitted('delete')[0]).toEqual(['session-active'])
  })

  it('renders an empty state when there are no sessions', () => {
    const wrapper = mountList({ sessions: [] })

    expect(wrapper.find('.session-item').exists()).toBe(false)
    expect(wrapper.find('.empty-sessions').text()).toBe('暂无历史会话')
  })
})
