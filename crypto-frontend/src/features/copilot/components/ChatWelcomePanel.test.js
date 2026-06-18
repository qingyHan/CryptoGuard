import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import ChatWelcomePanel from './ChatWelcomePanel.vue'

const quickCommands = [
  {
    label: '深度行情诊断',
    command: '帮我深度诊断一下当前的K线走势和量化预测数据',
    icon: 'Aim'
  },
  {
    label: '自然语言规则编译',
    command: '/rule 当 ETH 发生大于 500 万美元的巨鲸大单且成交量暴涨 3 倍时通知我',
    icon: 'Cpu'
  },
  {
    label: '反事实回放',
    command: '/replay 0xbc3a67d6db6c382f',
    icon: 'Histogram'
  }
]

const mountPanel = (props = {}) =>
  shallowMount(ChatWelcomePanel, {
    props: {
      quickCommands,
      ...props
    },
    global: {
      stubs: {
        'el-icon': { template: '<i><slot /></i>' },
        Cpu: { template: '<span />' },
        Aim: { template: '<span />' },
        Histogram: { template: '<span />' }
      }
    }
  })

describe('ChatWelcomePanel', () => {
  it('renders the welcome copy and all quick command labels', () => {
    const wrapper = mountPanel()

    expect(wrapper.text()).toContain('加密资产智能协同大脑')
    expect(wrapper.text()).toContain('思考-行动-观察')
    expect(wrapper.findAll('.command-card')).toHaveLength(3)
    expect(wrapper.text()).toContain('深度行情诊断')
    expect(wrapper.text()).toContain('自然语言规则编译')
    expect(wrapper.text()).toContain('反事实回放')
  })

  it('emits the selected quick command payload', async () => {
    const wrapper = mountPanel()

    await wrapper.findAll('.command-card')[1].trigger('click')

    expect(wrapper.emitted('apply-command')[0]).toEqual([quickCommands[1].command])
  })
})
