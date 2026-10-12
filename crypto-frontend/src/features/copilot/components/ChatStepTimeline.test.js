import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import ChatStepTimeline from './ChatStepTimeline.vue'

const Passthrough = {
  template: '<div><slot name="title" /><slot /></div>'
}

const steps = [
  {
    stepNumber: 1,
    durationMs: 12,
    thought: '读取行情',
    action: 'query_market',
    actionInput: '{"symbol":"BTC-USDT"}',
    observation: '{"price":100}'
  },
  {
    stepNumber: 2,
    durationMs: 8,
    thought: '形成结论',
    action: 'final_answer',
    observation: 'ok'
  }
]

const mountTimeline = (props = {}) =>
  shallowMount(ChatStepTimeline, {
    props: {
      steps,
      ...props
    },
    global: {
      stubs: {
        'el-collapse': Passthrough,
        'el-collapse-item': Passthrough,
        'el-scrollbar': Passthrough
      }
    }
  })

describe('ChatStepTimeline', () => {
  it('does not infer evidence qualification from tool execution or fallback', () => {
    const wrapper = mountTimeline({ isTemplateFallback: true })
    expect(wrapper.text()).toContain('证据资格未知')
    expect(wrapper.text()).not.toContain('项目证据不足')
    expect(wrapper.find('.grounded').exists()).toBe(false)
  })
  it('renders evidence counts, fallback marker and step details', () => {
    const wrapper = mountTimeline({
      grounded: true,
      evidenceCount: 1,
      isTemplateFallback: true,
      fallbackReason: 'template_low_confidence'
    })

    expect(wrapper.text()).toContain('2 条记录')
    expect(wrapper.text()).toContain('1 次工具调用')
    expect(wrapper.text()).toContain('项目证据 1 项')
    expect(wrapper.text()).toContain('降级：template_low_confidence')
    expect(wrapper.text()).toContain('执行记录（2 条）')
    expect(wrapper.text()).toContain('步骤 1 · 耗时 12ms')
    expect(wrapper.text()).not.toContain('思考')
    expect(wrapper.find('.spinning').exists()).toBe(false)
    expect(wrapper.text()).toContain('读取行情')
    expect(wrapper.text()).toContain('query_market({"symbol":"BTC-USDT"})')
    expect(wrapper.find('.observation-pre').text()).toContain('"price": 100')
  })

  it('omits the timeline when there are no steps', () => {
    const wrapper = mountTimeline({ steps: [] })

    expect(wrapper.find('.investigation-accordion-container').exists()).toBe(false)
  })

  it('does not invent a step explanation for records without one', () => {
    const wrapper = mountTimeline({ steps: [{ ...steps[0], thought: '' }] })
    expect(wrapper.text()).not.toContain('步骤说明')
    expect(wrapper.text()).toContain('返回记录')
  })

  it('shows an explicit missing evidence marker for ungrounded fallback answers', () => {
    const wrapper = mountTimeline({
      isTemplateFallback: true,
      fallbackReason: 'missing_project_tool_call',
      grounded: false,
      evidenceCount: 0,
      dataMissingReason: 'missing_project_tool_call'
    })

    expect(wrapper.text()).toContain('项目证据不足')
    expect(wrapper.text()).toContain('missing_project_tool_call')
  })
})
