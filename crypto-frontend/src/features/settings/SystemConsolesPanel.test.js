import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import SystemConsolesPanel from './SystemConsolesPanel.vue'
import { getSystemConsoles } from '@/api/systemConsoles'
vi.mock('@/api/systemConsoles', () => ({ getSystemConsoles: vi.fn() }))
describe('system consoles panel', () => {
  it('opens only configured links in a protected new tab and clears them on denied refresh', async () => {
    const entries = [
      {
        id: 'grafana',
        name: 'Grafana',
        status: 'UNKNOWN',
        checkScope: 'NOT_CHECKED',
        consoleUrl: 'https://ops.example.com',
        checkedAt: null
      }
    ]
    getSystemConsoles.mockResolvedValueOnce(entries)
    const wrapper = mount(SystemConsolesPanel, {
      global: { stubs: { ElButton: { template: '<button><slot /></button>' } } }
    })
    await flushPromises()
    expect(wrapper.get('a').attributes('rel')).toBe('noopener noreferrer')
    expect(wrapper.get('a').attributes('target')).toBe('_blank')
    expect(wrapper.text()).toContain('未接入健康探针')
    getSystemConsoles.mockRejectedValueOnce({ response: { status: 403 } })
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.find('a').exists()).toBe(false)
    expect(wrapper.get('[role="alert"]').text()).toContain('无权读取')
    getSystemConsoles.mockResolvedValueOnce(entries)
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.find('a').exists()).toBe(true)
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    wrapper.unmount()
  })
})
