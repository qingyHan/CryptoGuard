import { beforeEach, describe, expect, it, vi } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import Login from './Login.vue'
const mocks = vi.hoisted(() => ({
  login: vi.fn(),
  replace: vi.fn(),
  success: vi.fn(),
  error: vi.fn()
}))
vi.mock('@/api/auth', () => ({ login: mocks.login, startDevelopmentDemoSession: vi.fn() }))
vi.mock('vue-router', () => ({
  useRouter: () => ({ replace: mocks.replace }),
  useRoute: () => ({ query: {} })
}))
vi.mock('element-plus', () => ({ ElMessage: { success: mocks.success, error: mocks.error } }))
describe('login page lifecycle', () => {
  beforeEach(() => Object.values(mocks).forEach((mock) => mock.mockReset()))
  it.each(['resolve', 'reject'])('ignores late %s after leaving login', async (outcome) => {
    const wrapper = shallowMount(Login, { global: { stubs: { 'router-link': true } } })
    wrapper.vm.form.username = 'test'
    wrapper.vm.form.password = 'test-only'
    let complete
    mocks.login.mockImplementationOnce(
      () =>
        new Promise((resolve, reject) => {
          complete = outcome === 'resolve' ? resolve : reject
        })
    )
    const pending = wrapper.vm.submitLogin()
    wrapper.unmount()
    complete(outcome === 'resolve' ? { accessToken: 'test' } : new Error('late'))
    await pending
    expect(mocks.success).not.toHaveBeenCalled()
    expect(mocks.error).not.toHaveBeenCalled()
    expect(mocks.replace).not.toHaveBeenCalled()
  })
})
