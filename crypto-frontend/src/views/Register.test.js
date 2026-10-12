import { beforeEach, describe, expect, it, vi } from 'vitest'
import { shallowMount, flushPromises } from '@vue/test-utils'
import Register from './Register.vue'

const mocks = vi.hoisted(() => ({
  register: vi.fn(),
  push: vi.fn(),
  notify: vi.fn(),
  error: vi.fn()
}))
vi.mock('@/api/auth', () => ({ registerAccount: mocks.register }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push }) }))
vi.mock('element-plus', async (importOriginal) => ({
  ...(await importOriginal()),
  ElNotification: mocks.notify,
  ElMessage: { error: mocks.error }
}))
const mountPage = () => {
  const wrapper = shallowMount(Register, { global: { stubs: { 'router-link': true } } })
  wrapper.vm.formRef = { validate: vi.fn().mockResolvedValue(true) }
  wrapper.vm.form.username = 'test-user'
  return wrapper
}
describe('registration lifecycle', () => {
  beforeEach(() => {
    Object.values(mocks).forEach((mock) => mock.mockReset())
  })
  it('does not submit if validation finishes after unmount', async () => {
    const wrapper = mountPage()
    let validate
    wrapper.vm.formRef = {
      validate: () =>
        new Promise((resolve) => {
          validate = resolve
        })
    }
    const pending = wrapper.vm.handleRegister()
    wrapper.unmount()
    validate(true)
    await pending
    expect(mocks.register).not.toHaveBeenCalled()
  })
  it.each(['resolve', 'reject'])('ignores late registration %s after unmount', async (outcome) => {
    const wrapper = mountPage()
    let complete
    mocks.register.mockImplementationOnce(
      () =>
        new Promise((resolve, reject) => {
          complete = outcome === 'resolve' ? resolve : reject
        })
    )
    const pending = wrapper.vm.handleRegister()
    await flushPromises()
    wrapper.unmount()
    complete(outcome === 'resolve' ? {} : new Error('late'))
    await pending
    expect(mocks.notify).not.toHaveBeenCalled()
    expect(mocks.error).not.toHaveBeenCalled()
    expect(mocks.push).not.toHaveBeenCalled()
  })
  it('does not duplicate a pending request and retains normal success behavior', async () => {
    const wrapper = mountPage()
    let complete
    mocks.register.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve
        })
    )
    const pending = wrapper.vm.handleRegister()
    await flushPromises()
    await wrapper.vm.handleRegister()
    expect(mocks.register).toHaveBeenCalledTimes(1)
    complete({})
    await pending
    expect(mocks.notify).toHaveBeenCalledOnce()
    expect(mocks.push).toHaveBeenCalledWith('/login')
    expect(wrapper.vm.loading).toBe(false)
    wrapper.unmount()
  })
})
