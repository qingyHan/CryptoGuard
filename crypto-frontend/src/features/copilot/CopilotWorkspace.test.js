import { beforeEach, describe, expect, it, vi } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import CopilotWorkspace from './CopilotWorkspace.vue'
import { useCopilotLaunchStore } from './stores/copilotLaunch'

const routeState = vi.hoisted(() => ({
  fullPath: '/copilot?context=ALERT&symbol=ETH-USDT&alertId=alert-42',
  query: {
    context: 'ALERT',
    symbol: 'ETH-USDT',
    alertId: 'alert-42',
    from: '/alerts'
  }
}))

vi.mock('vue-router', () => ({
  useRoute: () => routeState
}))

const PageShellStub = {
  name: 'PageShell',
  template: '<main><slot name="actions" /><slot /></main>'
}

const ChatPanelStub = {
  name: 'ChatPanel',
  props: ['context'],
  template: '<section class="chat-panel-stub" />'
}

describe('CopilotWorkspace', () => {
  let pinia

  beforeEach(() => {
    pinia = createPinia()
    setActivePinia(pinia)
  })

  it('owns the full-page conversation and consumes prepared alert context', () => {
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
  })
})
