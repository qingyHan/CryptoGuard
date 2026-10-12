import { describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { ref, nextTick } from 'vue'
import SettingsWorkspace from './SettingsWorkspace.vue'
import { fetchMe } from '@/api/auth'
vi.mock('@/api/auth', () => ({ fetchMe: vi.fn().mockResolvedValue({ roles: [] }) }))

const state = vi.hoisted(() => ({ error: null }))
vi.mock('@/composables/useTheme', () => ({
  useTheme: () => ({ themeStorageError: state.error })
}))

describe('SettingsWorkspace', () => {
  it.each([
    ['ROLE_ADMIN', true],
    ['ROLE_OPS', false],
    ['ROLE_USER', false]
  ])('gates model configuration on server identity %s', async (role, visible) => {
    state.error = ref(false)
    fetchMe.mockResolvedValueOnce({ roles: [role] })
    const wrapper = shallowMount(SettingsWorkspace, {
      global: { stubs: { PageShell: { template: '<main><slot /></main>' } } }
    })
    await flushPromises()
    expect(wrapper.find('ai-configuration-panel-stub').exists()).toBe(visible)
    expect(wrapper.find('system-consoles-panel-stub').exists()).toBe(role !== 'ROLE_USER')
    wrapper.unmount()
  })
  it('keeps the existing theme control and displays storage failure only when present', async () => {
    state.error = ref(false)
    const wrapper = shallowMount(SettingsWorkspace, {
      global: { stubs: { PageShell: { template: '<main><slot /></main>' } } }
    })
    expect(wrapper.find('theme-switcher-stub').exists()).toBe(true)
    expect(wrapper.text()).toContain('本浏览器偏好')
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
    state.error.value = true
    await nextTick()
    expect(wrapper.get('[role="status"]').text()).toContain('仅在本次会话生效')
    state.error.value = false
    await nextTick()
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
    wrapper.unmount()
  })
})
