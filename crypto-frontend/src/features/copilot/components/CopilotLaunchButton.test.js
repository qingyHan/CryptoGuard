import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import CopilotLaunchButton from './CopilotLaunchButton.vue'
import { useCopilotLaunchStore } from '../stores/copilotLaunch'

const routerPush = vi.hoisted(() => vi.fn())

vi.mock('vue-router', () => ({
  useRouter: () => ({ push: routerPush })
}))

describe('CopilotLaunchButton', () => {
  let pinia

  beforeEach(() => {
    routerPush.mockReset()
    pinia = createPinia()
    setActivePinia(pinia)
  })

  it('prepares rich context and navigates with stable identifiers only', async () => {
    const wrapper = mount(CopilotLaunchButton, {
      props: {
        context: {
          kind: 'DATA_QUALITY',
          symbol: 'ETHUSDT',
          alertId: 'dq-7',
          sourceRoute: '/dq-quarantine',
          label: '来自质量隔离台',
          initialMessage: '检查当前异常数据源'
        }
      },
      global: {
        plugins: [pinia],
        stubs: {
          'el-button': {
            emits: ['click'],
            template: '<button type="button" @click="$emit(\'click\')"><slot /></button>'
          }
        }
      }
    })

    await wrapper.get('button').trigger('click')

    expect(useCopilotLaunchStore().pendingContext).toMatchObject({
      kind: 'DATA_QUALITY',
      symbol: 'ETH-USDT',
      label: '来自质量隔离台',
      initialMessage: '检查当前异常数据源'
    })
    expect(routerPush).toHaveBeenCalledWith({
      name: 'Copilot',
      query: {
        context: 'DATA_QUALITY',
        symbol: 'ETH-USDT',
        alertId: 'dq-7',
        from: '/dq-quarantine'
      }
    })
    expect(JSON.stringify(routerPush.mock.calls[0])).not.toContain('检查当前异常数据源')
  })
})
