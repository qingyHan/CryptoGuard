import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import CopilotWorkspace from './CopilotWorkspace.vue'
import { useCopilotLaunchStore } from './stores/copilotLaunch'

const routeState = vi.hoisted(() => ({
  name: 'Copilot',
  fullPath: '/copilot?context=ALERT&symbol=ETH-USDT&alertId=alert-42',
  query: {
    context: 'ALERT',
    symbol: 'ETH-USDT',
    alertId: 'alert-42',
    from: '/alerts'
  }
}))

vi.mock('vue-router', () => ({
  useRoute: () => routeState,
  useRouter: () => ({ push: vi.fn() })
}))

const PageShellStub = {
  name: 'PageShell',
  template: '<main><slot name="actions" /><slot /></main>'
}

const ChatPanelStub = {
  name: 'ChatPanel',
  props: ['context'],
  emits: ['data-state-change', 'busy-change'],
  mounted() {
    this.$emit('data-state-change', { state: 'success' })
  },
  template: '<section class="chat-panel-stub" />'
}

describe('CopilotWorkspace', () => {
  let pinia

  beforeEach(() => {
    pinia = createPinia()
    setActivePinia(pinia)
  })

  it('returns focus to the full-page entry when narrowing a focused dock without replacing chat', async () => {
    const wrapper = shallowMount(CopilotWorkspace, {
      attachTo: document.body,
      props: { docked: true },
      global: {
        plugins: [pinia],
        stubs: {
          PageShell: PageShellStub,
          ChatPanel: { ...ChatPanelStub, template: '<textarea />' },
          ElButton: { template: '<button><slot /></button>' }
        }
      }
    })
    await wrapper.find('.dock-toggle').trigger('click')
    const input = wrapper.find('textarea').element
    input.focus()
    expect(document.activeElement).toBe(input)
    await wrapper.setProps({ dockAvailable: false })
    await flushPromises()
    expect(document.activeElement.textContent).toBe('全屏展开')
    expect(wrapper.find('textarea').element).toBe(input)
    expect(wrapper.find('.dock-toggle').exists()).toBe(false)
    await wrapper.setProps({ docked: false })
    await flushPromises()
    expect(document.activeElement.id).toBe('copilot-shared-conversation')
    expect(wrapper.find('textarea').element).toBe(input)
    wrapper.unmount()
  })

  it('does not steal focus from the business page when dock availability changes', async () => {
    const outside = document.createElement('button')
    document.body.append(outside)
    const wrapper = shallowMount(CopilotWorkspace, {
      attachTo: document.body,
      props: { docked: true },
      global: { plugins: [pinia], stubs: { PageShell: PageShellStub, ChatPanel: ChatPanelStub } }
    })
    outside.focus()
    await wrapper.setProps({ dockAvailable: false })
    await flushPromises()
    expect(document.activeElement).toBe(outside)
    wrapper.unmount()
    outside.remove()
  })

  it('starts docked minimized and resizes without replacing the conversation', async () => {
    const wrapper = shallowMount(CopilotWorkspace, {
      props: { docked: true },
      global: {
        plugins: [pinia],
        stubs: {
          PageShell: PageShellStub,
          ChatPanel: ChatPanelStub,
          ElButton: { template: '<button><slot /></button>' }
        }
      }
    })
    const instance = wrapper.findComponent(ChatPanelStub).vm
    expect(wrapper.classes()).toContain('is-minimized')
    expect(wrapper.find('#copilot-shared-conversation').attributes('style')).toContain(
      'display: none'
    )
    await wrapper.find('.dock-toggle').trigger('click')
    expect(wrapper.classes()).not.toContain('is-minimized')
    const slider = wrapper.find('input[type="range"]')
    expect(slider.attributes('min')).toBe('400')
    expect(slider.attributes('max')).toBe('480')
    await slider.setValue('480')
    expect(wrapper.attributes('style')).toContain('--copilot-dock-width: 480px')
    await wrapper.find('.dock-toggle').trigger('click')
    expect(wrapper.classes()).toContain('is-minimized')
    expect(wrapper.findComponent(ChatPanelStub).vm).toBe(instance)
    await wrapper.setProps({ docked: false })
    expect(wrapper.find('#copilot-shared-conversation').attributes('style') || '').not.toContain(
      'display: none'
    )
    expect(wrapper.findComponent(ChatPanelStub).vm).toBe(instance)
    wrapper.unmount()
  })

  it('queues same-route context and replaces the chat only after idle explicit confirmation', async () => {
    const wrapper = shallowMount(CopilotWorkspace, {
      global: {
        plugins: [pinia],
        stubs: {
          PageShell: PageShellStub,
          ChatPanel: ChatPanelStub,
          ElButton: { template: '<button><slot /></button>' }
        }
      }
    })
    const panel = wrapper.findComponent(ChatPanelStub)
    const original = panel.vm
    panel.vm.$emit('busy-change', true)
    useCopilotLaunchStore().prepare({
      kind: 'MARKET',
      symbol: 'BTC-USDT',
      initialMessage: '新的问题'
    })
    await flushPromises()
    expect(wrapper.find('[role="status"]').exists()).toBe(true)
    expect(wrapper.findComponent(ChatPanelStub).vm).toBe(original)
    const accept = wrapper.find('[role="status"] button')
    expect(accept.attributes('disabled')).toBeDefined()
    panel.vm.$emit('busy-change', false)
    await flushPromises()
    await accept.trigger('click')
    expect(wrapper.findComponent(ChatPanelStub).vm === original).toBe(false)
    expect(wrapper.findComponent(ChatPanelStub).props('context').initialMessage).toBe('新的问题')
    expect(useCopilotLaunchStore().pendingContext).toBeNull()
    wrapper.unmount()
  })

  it('owns the full-page conversation and consumes prepared alert context', async () => {
    const launchStore = useCopilotLaunchStore()
    launchStore.prepare({
      kind: 'ALERT',
      symbol: 'ETH-USDT',
      alertId: 'alert-42',
      evidenceNodeIds: ['depth-1'],
      label: '来自智能追因 · ETH-USDT',
      initialMessage: '继续验证证据'
    })

    const wrapper = shallowMount(CopilotWorkspace, {
      global: {
        plugins: [pinia],
        stubs: { PageShell: PageShellStub, ChatPanel: ChatPanelStub }
      }
    })
    await flushPromises()

    const panel = wrapper.findComponent(ChatPanelStub)
    expect(panel.exists()).toBe(true)
    expect(panel.props('context')).toMatchObject({
      kind: 'ALERT',
      symbol: 'ETH-USDT',
      alertId: 'alert-42',
      evidenceNodeIds: ['depth-1'],
      label: '来自智能追因 · ETH-USDT',
      initialMessage: '继续验证证据'
    })
    expect(launchStore.pendingContext).toBeNull()
    expect(wrapper.text()).toContain('只读建议')
    expect(wrapper.text()).toContain('证据约束')
    expect(wrapper.find('main').attributes('data-state')).toBe('success')
    expect(wrapper.find('main').attributes('aria-busy')).toBe('false')
  })

  it('keeps the same chat instance when switching between docked and full-page presentation', async () => {
    const wrapper = shallowMount(CopilotWorkspace, {
      global: { plugins: [pinia], stubs: { PageShell: PageShellStub, ChatPanel: ChatPanelStub } }
    })
    const instance = wrapper.findComponent(ChatPanelStub).vm
    await wrapper.setProps({ docked: true })
    expect(wrapper.findComponent(ChatPanelStub).vm).toBe(instance)
    expect(wrapper.classes()).toContain('is-docked')
    await wrapper.setProps({ docked: false })
    expect(wrapper.findComponent(ChatPanelStub).vm).toBe(instance)
    wrapper.unmount()
  })
})
