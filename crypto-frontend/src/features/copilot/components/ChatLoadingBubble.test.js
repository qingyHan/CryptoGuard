import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import ChatLoadingBubble from './ChatLoadingBubble.vue'

const mountBubble = (props = {}) =>
  shallowMount(ChatLoadingBubble, {
    props: {
      stage: '正在多步推理与交叉验证…',
      elapsed: 7,
      ...props
    },
    global: {
      stubs: {
        'el-icon': { template: '<i><slot /></i>' },
        Cpu: { template: '<span />' }
      }
    }
  })

describe('ChatLoadingBubble', () => {
  it('renders the active loading stage and elapsed seconds', () => {
    const wrapper = mountBubble()

    expect(wrapper.classes()).toContain('is-agent')
    expect(wrapper.find('.pulse-text').text()).toBe('正在多步推理与交叉验证…')
    expect(wrapper.find('.elapsed-badge').text()).toBe('7s')
    expect(wrapper.find('.dot-flashing').exists()).toBe(true)
  })
})
