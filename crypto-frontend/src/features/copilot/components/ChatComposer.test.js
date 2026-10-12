import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import ChatComposer from './ChatComposer.vue'

const InputStub = {
  props: ['modelValue'],
  emits: ['update:modelValue', 'input'],
  template: `
    <textarea
      class="input-stub"
      :value="modelValue"
      @input="$emit('update:modelValue', $event.target.value); $emit('input', $event.target.value)"
    />
  `
}

const ButtonStub = {
  emits: ['click'],
  template: '<button type="button" @click="$emit(\'click\', $event)"><slot /></button>'
}

const suggestions = [
  { cmd: '/rule ', desc: '编译 CEP 规则' },
  { cmd: '/replay ', desc: '反事实回放' }
]

const mountComposer = (props = {}) =>
  shallowMount(ChatComposer, {
    props: {
      modelValue: '',
      loading: false,
      showSuggestions: false,
      suggestions,
      ...props
    },
    global: {
      stubs: {
        'el-input': InputStub,
        'el-button': ButtonStub,
        'el-icon': { template: '<i><slot /></i>' },
        Cpu: { template: '<span />' }
      }
    }
  })

describe('ChatComposer', () => {
  it('emits input model updates and send command from the composer controls', async () => {
    const wrapper = mountComposer()

    await wrapper.find('textarea').setValue('诊断 BTC')
    await wrapper.find('.send-btn').trigger('click')

    expect(wrapper.emitted('update:modelValue')[0]).toEqual(['诊断 BTC'])
    expect(wrapper.emitted('input')[0]).toEqual(['诊断 BTC'])
    expect(wrapper.emitted('send')).toHaveLength(1)
    expect(wrapper.text()).toContain('发送指令')
  })

  it('renders slash suggestions and emits the selected suggestion payload', async () => {
    const wrapper = mountComposer({
      showSuggestions: true
    })

    expect(wrapper.find('.slash-suggestions').exists()).toBe(true)
    expect(wrapper.text()).toContain('快捷风控协作指令集')
    expect(wrapper.text()).toContain('/rule ')
    expect(wrapper.text()).toContain('编译 CEP 规则')

    await wrapper.findAll('.suggestion-item')[1].trigger('click')

    expect(wrapper.emitted('select-suggestion')[0]).toEqual([suggestions[1]])
  })

  it('shows stop control only for an active cancellable request', async () => {
    const wrapper = mountComposer({
      loading: true,
      canStop: true,
      modelValue: '仍在推理'
    })

    expect(wrapper.text()).toContain('停止接收')
    await wrapper.find('.send-btn').trigger('click')

    expect(wrapper.emitted('stop')).toHaveLength(1)
    expect(wrapper.emitted('send')).toBeUndefined()
  })

  it('does not offer a fake stop action during history loading', () => {
    const wrapper = mountComposer({ loading: true, canStop: false })
    expect(wrapper.text()).toContain('加载历史中')
    expect(wrapper.text()).not.toContain('停止接收')
    expect(wrapper.find('.send-btn').attributes('disabled')).toBeDefined()
  })
})
