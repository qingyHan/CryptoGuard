import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import AiConfigurationPanel from './AiConfigurationPanel.vue'
import { getAiConfiguration } from '@/api/aiConfiguration'
vi.mock('@/api/aiConfiguration', () => ({ getAiConfiguration: vi.fn() }))
const payload = {
  forcedOff: true,
  canAttemptLlm: false,
  timeoutSeconds: 30,
  maxRetries: 0,
  providers: []
}
const render = () =>
  mount(AiConfigurationPanel, {
    global: { stubs: { ElButton: { template: '<button><slot /></button>' } } }
  })
describe('AI configuration read-only panel', () => {
  it('discloses untested capability and clears prior state on denied refresh', async () => {
    getAiConfiguration.mockResolvedValueOnce(payload)
    const wrapper = render()
    await flushPromises()
    expect(wrapper.text()).toContain('环境强制禁用')
    expect(wrapper.text()).toContain('未验证')
    getAiConfiguration.mockRejectedValueOnce({ response: { status: 403 } })
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).not.toContain('环境强制禁用')
    expect(wrapper.get('[role="alert"]').text()).toContain('无权读取')
    getAiConfiguration.mockResolvedValueOnce(payload)
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    wrapper.unmount()
  })
  it('does not turn a failed read into missing configuration', async () => {
    getAiConfiguration.mockRejectedValueOnce(new Error('unavailable'))
    const wrapper = render()
    await flushPromises()
    expect(wrapper.text()).toContain('当前无法判断')
    expect(wrapper.text()).not.toContain('模型配置不完整')
    wrapper.unmount()
  })
})
