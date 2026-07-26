import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import Layout from '@/features/layout/AppLayoutWorkspace.vue'
import { useAppStore } from '@/stores'

const routerMocks = vi.hoisted(() => ({
  push: vi.fn(),
  replace: vi.fn()
}))

const authApi = vi.hoisted(() => ({
  logout: vi.fn(),
  fetchMe: vi.fn(),
  getUserProfile: vi.fn()
}))

const alertApi = vi.hoisted(() => ({
  getUnreadCount: vi.fn()
}))

const websocketApi = vi.hoisted(() => ({
  connect: vi.fn(),
  disconnect: vi.fn(),
  connected: { value: false }
}))

const devLog = vi.hoisted(() => ({
  devError: vi.fn()
}))

vi.mock('vue-router', () => ({
  useRoute: () => ({
    path: '/dashboard',
    meta: { title: '仪表盘' }
  }),
  useRouter: () => routerMocks
}))

vi.mock('@/api/auth', () => authApi)
vi.mock('@/api/alert', () => alertApi)
vi.mock('@/utils/devLog', () => devLog)
vi.mock('@/composables/useWebSocket', () => ({
  useWebSocket: () => websocketApi
}))

vi.mock('element-plus', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    ElMessageBox: {
      confirm: vi.fn()
    }
  }
})

const makeComponent = (name) => ({
  name,
  template: '<div><slot name="title" /><slot /></div>'
})

const makeStaticComponent = (name) => ({
  name,
  template: '<div></div>'
})

const stubs = {
  'el-container': makeComponent('ElContainer'),
  'el-aside': makeComponent('ElAside'),
  'el-menu': makeComponent('ElMenu'),
  'el-menu-item': {
    name: 'ElMenuItem',
    props: ['index'],
    template: '<div><slot name="title" /><slot /></div>'
  },
  'el-icon': makeComponent('ElIcon'),
  'el-header': makeComponent('ElHeader'),
  'el-main': makeComponent('ElMain'),
  'el-button': makeComponent('ElButton'),
  'el-tooltip': makeComponent('ElTooltip'),
  'el-badge': makeComponent('ElBadge'),
  'el-avatar': makeComponent('ElAvatar'),
  'router-view': makeStaticComponent('RouterView'),
  BellFilled: makeStaticComponent('BellFilledIcon'),
  Clock: makeStaticComponent('ClockIcon'),
  Coin: makeStaticComponent('CoinIcon'),
  DataAnalysis: makeStaticComponent('DataAnalysisIcon'),
  DataLine: makeStaticComponent('DataLineIcon'),
  Expand: makeStaticComponent('ExpandIcon'),
  Fold: makeStaticComponent('FoldIcon'),
  Histogram: makeStaticComponent('HistogramIcon'),
  PieChart: makeStaticComponent('PieChartIcon'),
  Share: makeStaticComponent('ShareIcon'),
  Setting: makeStaticComponent('SettingIcon'),
  SwitchButton: makeStaticComponent('SwitchButtonIcon'),
  TrendCharts: makeStaticComponent('TrendChartsIcon'),
  User: makeStaticComponent('UserIcon'),
  WarningFilled: makeStaticComponent('WarningFilledIcon')
}

async function mountLayout() {
  const pinia = createPinia()
  setActivePinia(pinia)

  const wrapper = shallowMount(Layout, {
    global: {
      plugins: [pinia],
      stubs
    }
  })

  await flushPromises()
  return wrapper
}

describe('Layout view', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.clearAllMocks()
    authApi.logout.mockResolvedValue({})
    alertApi.getUnreadCount.mockResolvedValue(0)
    websocketApi.connect.mockResolvedValue(true)
    devLog.devError.mockReset()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('should expose data lineage entry for regular authenticated users', async () => {
    authApi.getUserProfile.mockReturnValue({
      username: 'user-a',
      roles: ['ROLE_USER']
    })
    authApi.fetchMe.mockResolvedValue({
      username: 'user-a',
      roles: ['ROLE_USER']
    })

    const wrapper = await mountLayout()

    expect(wrapper.text()).toContain('数据血缘')
    expect(wrapper.text()).not.toContain('交易对管理')
    expect(wrapper.text()).not.toContain('存储治理')

    wrapper.unmount()
  })

  it('should keep existing admin and ops menu filtering while adding data lineage entry', async () => {
    authApi.getUserProfile.mockReturnValue({
      username: 'ops-admin',
      roles: ['ROLE_ADMIN', 'ROLE_OPS']
    })
    authApi.fetchMe.mockResolvedValue({
      username: 'ops-admin',
      roles: ['ROLE_ADMIN', 'ROLE_OPS']
    })

    const wrapper = await mountLayout()

    expect(wrapper.text()).toContain('数据血缘')
    expect(wrapper.text()).toContain('交易对管理')
    expect(wrapper.text()).toContain('存储治理')

    wrapper.unmount()
  })

  it('should mount global realtime banner in the workspace shell', async () => {
    authApi.getUserProfile.mockReturnValue({
      username: 'user-a',
      roles: ['ROLE_USER']
    })
    authApi.fetchMe.mockResolvedValue({
      username: 'user-a',
      roles: ['ROLE_USER']
    })

    const wrapper = await mountLayout()

    expect(wrapper.findComponent({ name: 'GlobalRealtimeBanner' }).exists()).toBe(true)

    wrapper.unmount()
  })

  it('routes unread-count failures through devError while degrading global health', async () => {
    const error = new Error('unread service unavailable')
    authApi.getUserProfile.mockReturnValue({
      username: 'user-a',
      roles: ['ROLE_USER']
    })
    authApi.fetchMe.mockResolvedValue({
      username: 'user-a',
      roles: ['ROLE_USER']
    })
    alertApi.getUnreadCount.mockRejectedValue(error)

    const wrapper = await mountLayout()
    const appStore = useAppStore()

    expect(appStore.unreadAlertCount).toBe(0)
    expect(appStore.systemHealth).toBe('warning')
    expect(devLog.devError).toHaveBeenCalledWith('Failed to fetch unread count:', error)

    wrapper.unmount()
  })
})
