import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import Layout from '@/features/layout/AppLayoutWorkspace.vue'
import { useAppStore } from '@/stores'
import { ElMessage, ElMessageBox } from 'element-plus'
import { createRouter, createMemoryHistory } from 'vue-router'
import { useCopilotLaunchStore } from '@/features/copilot/stores/copilotLaunch'

const marketApi = vi.hoisted(() => ({ getMarketPrice: vi.fn() }))
const sourceHealthApi = vi.hoisted(() => vi.fn())
vi.mock('@/api/market', () => marketApi)
vi.mock('@/api/monitor', () => ({
  getSourceHealth: sourceHealthApi,
  getDataFlowOverview: vi.fn().mockResolvedValue({
    kafka: { status: 'RUNNING' },
    flink: { status: 'RUNNING' },
    clickhouse: { status: 'RUNNING' }
  })
}))

const routerMocks = vi.hoisted(() => ({
  real: false,
  push: vi.fn(),
  replace: vi.fn(),
  // 菜单改为从 router meta 单源派生后，测试需提供一个最小路由表，
  // 结构对齐 router/index.js 的 Layout children（path 相对、meta.title/roles）。
  options: {
    routes: [
      {
        name: 'Layout',
        children: [
          {
            path: 'dashboard',
            meta: { title: '运行总览', icon: 'DataAnalysis', navigationGroup: '观察' }
          },
          { path: 'copilot', meta: { title: '智能研判', icon: 'Cpu', navigationGroup: '调查' } },
          { path: 'data-lineage', meta: { title: '数据血缘', icon: 'Share' } },
          {
            path: 'symbol-management',
            meta: {
              title: '交易对管理',
              icon: 'Coin',
              roles: ['ROLE_ADMIN'],
              navigationGroup: '管理'
            }
          },
          {
            path: 'storage-governance',
            meta: { title: '存储治理', icon: 'DataLine', roles: ['ROLE_ADMIN', 'ROLE_OPS'] }
          }
        ]
      }
    ]
  }
}))

const authApi = vi.hoisted(() => ({
  logout: vi.fn(),
  fetchMe: vi.fn(),
  getUserProfile: vi.fn(),
  isDevelopmentDemoSession: vi.fn()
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

vi.mock('vue-router', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    useRoute: () =>
      routerMocks.real
        ? actual.useRoute()
        : {
            path: '/dashboard',
            meta: { title: '仪表盘' }
          },
    useRouter: () => (routerMocks.real ? actual.useRouter() : routerMocks)
  }
})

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
    ElMessage: { error: vi.fn() },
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
  CopilotWorkspace: {
    name: 'CopilotWorkspace',
    props: ['docked', 'dockAvailable'],
    template: '<section />'
  },
  'el-container': makeComponent('ElContainer'),
  'el-aside': makeComponent('ElAside'),
  'router-link': {
    props: ['to'],
    template: '<a :href="to"><slot /></a>'
  },
  'el-icon': makeComponent('ElIcon'),
  'el-header': makeComponent('ElHeader'),
  'el-main': makeComponent('ElMain'),
  'el-button': makeComponent('ElButton'),
  'el-tooltip': makeComponent('ElTooltip'),
  'el-badge': makeComponent('ElBadge'),
  'el-avatar': makeComponent('ElAvatar'),
  'el-dropdown': makeComponent('ElDropdown'),
  'router-view': makeStaticComponent('RouterView'),
  BellFilled: makeStaticComponent('BellFilledIcon'),
  CloseBold: makeStaticComponent('CloseBoldIcon'),
  Clock: makeStaticComponent('ClockIcon'),
  Coin: makeStaticComponent('CoinIcon'),
  Cpu: makeStaticComponent('CpuIcon'),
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

async function mountLayout(router) {
  const pinia = createPinia()
  setActivePinia(pinia)

  const wrapper = shallowMount(Layout, {
    global: {
      plugins: router ? [pinia, router] : [pinia],
      stubs
    }
  })

  await flushPromises()
  return wrapper
}

describe('Layout view', () => {
  const originalMatchMedia = window.matchMedia

  beforeEach(() => {
    routerMocks.real = false
    vi.useFakeTimers()
    vi.clearAllMocks()
    sourceHealthApi.mockResolvedValue({ status: 'HEALTHY', updatedAt: Date.now() })
    marketApi.getMarketPrice.mockResolvedValue({ price: 100, timestamp: Date.now() })
    authApi.logout.mockResolvedValue({})
    authApi.isDevelopmentDemoSession.mockReturnValue(false)
    alertApi.getUnreadCount.mockResolvedValue(0)
    websocketApi.connect.mockResolvedValue(true)
    devLog.devError.mockReset()
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    Object.defineProperty(window, 'matchMedia', {
      configurable: true,
      writable: true,
      value: originalMatchMedia
    })
    vi.useRealTimers()
  })

  it('groups permitted routes from metadata without exposing empty restricted groups', async () => {
    authApi.getUserProfile.mockReturnValue({ username: 'reader', roles: ['ROLE_USER'] })
    authApi.fetchMe.mockResolvedValue({ username: 'reader', roles: ['ROLE_USER'] })
    const wrapper = await mountLayout()
    const groups = wrapper.findAll('.navigation-group')
    expect(groups.map((group) => group.find('button').attributes('aria-label'))).toEqual([
      '观察导航分组',
      '调查导航分组',
      '其他导航分组'
    ])
    expect(groups[0].findAll('a').map((item) => item.attributes('href'))).toEqual(['/dashboard'])
    expect(wrapper.text()).not.toContain('管理')
    expect(wrapper.findAll('nav a').map((item) => item.attributes('href'))).toEqual([
      '/dashboard',
      '/copilot',
      '/data-lineage'
    ])
    expect(wrapper.find('button[aria-label="观察导航分组"]').exists()).toBe(true)
    await groups[0].find('button').trigger('click')
    expect(groups[0].find('button').attributes('aria-expanded')).toBe('false')
    expect(groups[0].find('ul').isVisible()).toBe(false)
    await wrapper.find('[aria-label="折叠侧边导航"]').trigger('click')
    expect(wrapper.findAll('.navigation-group-toggle')).toHaveLength(0)
    expect(wrapper.findAll('nav a').map((item) => item.attributes('href'))).toEqual([
      '/dashboard',
      '/copilot',
      '/data-lineage'
    ])
    expect(wrapper.find('nav a').attributes('aria-label')).toBe('运行总览')
    expect(wrapper.find('nav a').isVisible()).toBe(true)
    await wrapper.find('[aria-label="展开侧边导航"]').trigger('click')
    expect(wrapper.find('.navigation-group ul').isVisible()).toBe(false)
    wrapper.unmount()
  })

  it('retains one workspace across real router navigation and destroys it with the shell', async () => {
    let resizeWorkspace
    const disconnect = vi.fn()
    const observe = vi.fn()
    vi.stubGlobal(
      'ResizeObserver',
      class {
        constructor(callback) {
          resizeWorkspace = callback
        }
        observe = observe
        disconnect = disconnect
      }
    )
    routerMocks.real = true
    const page = { template: '<div />' }
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        {
          path: '/',
          name: 'Layout',
          component: page,
          children: [
            {
              path: 'dashboard',
              name: 'Dashboard',
              component: page,
              meta: { title: '运行总览', navigationGroup: '观察' }
            },
            {
              path: 'copilot',
              name: 'Copilot',
              component: page,
              meta: { title: '智能研判', navigationGroup: '调查' }
            }
          ]
        }
      ]
    })
    await router.push('/dashboard')
    await router.isReady()
    const wrapper = await mountLayout(router)
    expect(wrapper.findComponent({ name: 'CopilotWorkspace' }).exists()).toBe(false)
    await wrapper.find('[aria-label="调查导航分组"]').trigger('click')
    expect(wrapper.find('[aria-label="调查导航分组"]').attributes('aria-expanded')).toBe('false')
    await router.push('/copilot')
    await flushPromises()
    expect(wrapper.find('[aria-label="调查导航分组"]').attributes('aria-expanded')).toBe('true')
    expect(wrapper.find('a[href="/copilot"]').attributes('aria-current')).toBe('page')
    const workspace = wrapper.findComponent({ name: 'CopilotWorkspace' })
    const instance = workspace.vm
    expect(workspace.props('docked')).toBe(false)
    expect(observe).toHaveBeenCalledWith(wrapper.find('#main-content').element)
    expect(workspace.props('dockAvailable')).toBe(false)
    resizeWorkspace([{ contentRect: { width: 1201 } }])
    await flushPromises()
    expect(workspace.props('dockAvailable')).toBe(true)
    resizeWorkspace([{ contentRect: { width: 1200 } }])
    await flushPromises()
    expect(workspace.props('dockAvailable')).toBe(false)
    await router.push('/dashboard')
    await flushPromises()
    expect(wrapper.findComponent({ name: 'CopilotWorkspace' }).vm === instance).toBe(true)
    expect(workspace.props('docked')).toBe(true)
    await router.push('/copilot')
    await flushPromises()
    expect(wrapper.findComponent({ name: 'CopilotWorkspace' }).vm === instance).toBe(true)
    expect(workspace.props('docked')).toBe(false)
    const launchStore = useCopilotLaunchStore()
    launchStore.prepare({ initialMessage: '账户私有上下文' })
    wrapper.unmount()
    expect(disconnect).toHaveBeenCalledOnce()
    expect(workspace.exists()).toBe(false)
    expect(launchStore.pendingContext).toBeNull()
  })

  it('places the account only in the sidebar and preserves cancel and confirmed logout', async () => {
    authApi.fetchMe.mockResolvedValue({ displayName: '审查用户', username: 'reviewer' })
    const wrapper = await mountLayout()
    const account = wrapper.find('#primary-navigation .sidebar-account')
    expect(account.find('button').attributes('aria-label')).toBe('账户设置：审查用户')
    expect(wrapper.find('.layout-header .user-name').exists()).toBe(false)
    const menu = account.findComponent({ name: 'ElDropdown' })
    ElMessageBox.confirm.mockRejectedValueOnce('cancel')
    menu.vm.$emit('command', 'logout')
    await flushPromises()
    expect(authApi.logout).not.toHaveBeenCalled()
    ElMessageBox.confirm.mockResolvedValueOnce('confirm')
    menu.vm.$emit('command', 'logout')
    await flushPromises()
    expect(authApi.logout).toHaveBeenCalledOnce()
    expect(routerMocks.replace).toHaveBeenCalledWith('/login')
    wrapper.unmount()
  })

  it('replaces the old disclosure and separate settings row with one account menu', async () => {
    const wrapper = await mountLayout()
    const account = wrapper.find('.sidebar-account')
    expect(account.element.tagName).toBe('DIV')
    expect(wrapper.find('.sidebar-settings').exists()).toBe(false)
    expect(account.find('button').attributes('aria-label')).toMatch(/^账户设置：/)
    expect(account.findComponent({ name: 'ElAvatar' }).attributes('size')).toBe('24')
    wrapper.unmount()
  })

  it('keeps settings in the sidebar and removes header theme and decorative clock', async () => {
    const wrapper = await mountLayout()
    expect(wrapper.find('.layout-header .header-theme').exists()).toBe(false)
    expect(wrapper.find('.header-time').exists()).toBe(false)
    wrapper.findComponent({ name: 'ElDropdown' }).vm.$emit('command', 'settings')
    expect(routerMocks.push).toHaveBeenCalledWith('/settings')
    wrapper.unmount()
  })

  it('keeps source degradation independent from running infrastructure and recovers', async () => {
    sourceHealthApi.mockResolvedValue({ status: 'DEGRADED', updatedAt: Date.now() })
    const wrapper = await mountLayout()
    const store = useAppStore()
    expect(store.serviceStatus.kafka).toBe('healthy')
    expect(store.serviceStatus.sources).toBe('warning')
    expect(store.systemHealth).toBe('degraded')
    expect(sourceHealthApi).toHaveBeenCalledWith([], { errorFeedback: 'inline' })
    sourceHealthApi.mockResolvedValue({ status: 'HEALTHY', updatedAt: Date.now() })
    await wrapper.vm.refreshSystemHealth()
    expect(store.systemHealth).toBe('healthy')
    sourceHealthApi.mockRejectedValue(new Error('source endpoint unavailable'))
    await wrapper.vm.refreshSystemHealth()
    expect(store.serviceStatus.sources).toBe('error')
    expect(store.systemHealth).toBe('degraded')
    wrapper.unmount()
  })

  it.each([undefined, 0, -1, 'invalid', 1, Number.MAX_SAFE_INTEGER])(
    'does not call a source snapshot healthy with invalid or stale time %s',
    async (updatedAt) => {
      sourceHealthApi.mockResolvedValue({ status: 'HEALTHY', updatedAt })
      const wrapper = await mountLayout()
      expect(useAppStore().serviceStatus.sources).toBe('unknown')
      expect(useAppStore().systemHealth).toBe('checking')
      wrapper.unmount()
    }
  )

  it('should give feedback when a manual market refresh fails', async () => {
    const wrapper = await mountLayout()
    marketApi.getMarketPrice.mockRejectedValueOnce(new Error('offline'))
    await wrapper.find('[aria-label="更新行情"]').trigger('click')
    await flushPromises()
    expect(ElMessage.error).toHaveBeenCalledWith('行情更新失败，请检查连接后重试')
    wrapper.unmount()
  })

  it('后台报价失败使用页内提示，恢复后清除，不连续弹窗', async () => {
    marketApi.getMarketPrice.mockRejectedValueOnce(new Error('price not found'))
    const wrapper = await mountLayout()
    expect(marketApi.getMarketPrice).toHaveBeenCalledWith('BTC-USDT', 'fused', [], {
      errorFeedback: 'inline'
    })
    expect(wrapper.find('.header-price-warning').exists()).toBe(true)
    expect(ElMessage.error).not.toHaveBeenCalled()
    await wrapper.find('[aria-label="更新行情"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('.header-price-warning').exists()).toBe(false)
    wrapper.unmount()
  })

  it('unwraps the market response envelope before updating freshness state', async () => {
    const eventTime = Date.now() - 250
    marketApi.getMarketPrice.mockResolvedValueOnce({
      code: 200,
      data: {
        symbol: 'BTC-USDT',
        price: 101,
        sourceEventTimes: { okx: eventTime },
        timestamp: new Date(eventTime).toISOString()
      }
    })

    const wrapper = await mountLayout()
    const quote = useAppStore().realtimePrices.get('BTC-USDT')

    expect(quote?.price).toBe(101)
    expect(quote?.sourceEventTimes).toEqual({ okx: eventTime })
    wrapper.unmount()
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
    expect(wrapper.text()).toContain('智能研判')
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

  it('keeps cached roles when the profile endpoint is unavailable', async () => {
    authApi.getUserProfile.mockReturnValue({
      displayName: '本地演示',
      roles: ['ROLE_ADMIN', 'ROLE_OPS']
    })
    authApi.fetchMe.mockRejectedValue(new Error('backend unavailable'))
    authApi.isDevelopmentDemoSession.mockReturnValue(true)

    const wrapper = await mountLayout()

    expect(wrapper.text()).toContain('本地演示')
    expect(wrapper.text()).toContain('LOCAL DEMO')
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
    expect(appStore.systemHealth).toBe('degraded')
    expect(devLog.devError).toHaveBeenCalledWith('Failed to fetch unread count:', error)
    expect(alertApi.getUnreadCount).toHaveBeenCalledWith({ errorFeedback: 'inline' })
    expect(wrapper.find('[aria-label="查看预警消息：未读数获取失败"]').exists()).toBe(true)
    expect(wrapper.findComponent({ name: 'ElBadge' }).attributes('value')).toBe('?')
    alertApi.getUnreadCount.mockResolvedValueOnce(0)
    await wrapper.vm.fetchUnreadCount()
    await flushPromises()
    expect(wrapper.find('[aria-label="查看预警消息"]').exists()).toBe(true)
    expect(wrapper.findComponent({ name: 'ElBadge' }).attributes('value')).toBe('0')

    wrapper.unmount()
  })

  it('uses a dismissible off-canvas navigation on mobile viewports', async () => {
    Object.defineProperty(window, 'matchMedia', {
      configurable: true,
      writable: true,
      value: vi.fn().mockReturnValue({
        matches: true,
        addEventListener: vi.fn(),
        removeEventListener: vi.fn()
      })
    })
    authApi.getUserProfile.mockReturnValue({ username: 'mobile-user', roles: ['ROLE_USER'] })
    authApi.fetchMe.mockResolvedValue({ username: 'mobile-user', roles: ['ROLE_USER'] })

    const wrapper = await mountLayout()
    const aside = wrapper.find('.layout-aside')

    expect(aside.classes()).toContain('is-mobile')
    expect(aside.attributes('width')).toBe('min(280px, calc(100vw - 32px))')
    expect(aside.classes()).not.toContain('is-mobile-open')
    expect(wrapper.find('.mobile-nav-backdrop').exists()).toBe(false)

    await wrapper.find('.collapse-btn').trigger('click')
    expect(aside.classes()).toContain('is-mobile-open')
    expect(wrapper.find('.mobile-nav-backdrop').exists()).toBe(true)

    await wrapper.find('.mobile-nav-backdrop').trigger('click')
    expect(aside.classes()).not.toContain('is-mobile-open')

    wrapper.unmount()
  })

  it('keeps the newest unread count when requests finish out of order', async () => {
    const old = {}
    const latest = {}
    old.promise = new Promise((resolve, reject) => Object.assign(old, { resolve, reject }))
    latest.promise = new Promise((resolve, reject) => Object.assign(latest, { resolve, reject }))
    alertApi.getUnreadCount
      .mockResolvedValueOnce(0)
      .mockReturnValueOnce(old.promise)
      .mockReturnValueOnce(latest.promise)
    const wrapper = await mountLayout()
    const appStore = useAppStore()
    const oldRequest = wrapper.vm.fetchUnreadCount()
    const latestRequest = wrapper.vm.fetchUnreadCount()
    latest.resolve(7)
    await latestRequest
    old.reject(new Error('obsolete failure'))
    await oldRequest
    expect(appStore.unreadAlertCount).toBe(7)
    expect(appStore.systemHealth).not.toBe('degraded')
    wrapper.unmount()
  })

  it('degrades global health when unread count response is malformed', async () => {
    alertApi.getUnreadCount.mockResolvedValue({ count: 'not-a-number' })
    const wrapper = await mountLayout()
    const appStore = useAppStore()
    expect(appStore.unreadAlertCount).toBe(0)
    expect(appStore.systemHealth).toBe('degraded')
    expect(devLog.devError).toHaveBeenCalledWith(
      'Failed to fetch unread count:',
      expect.objectContaining({ message: '未读预警数量响应格式无效' })
    )
    wrapper.unmount()
  })

  it('unwraps the standard ApiResponse envelope for unread count', async () => {
    alertApi.getUnreadCount.mockResolvedValue({ code: 200, data: 12 })
    const wrapper = await mountLayout()
    expect(useAppStore().unreadAlertCount).toBe(12)
    wrapper.unmount()
  })

  it.each([{ data: null }, { data: false }, { data: 1.5 }, { code: 403, data: 5 }])(
    'preserves observed count on invalid refresh %j',
    async (response) => {
      const wrapper = await mountLayout()
      const store = useAppStore()
      store.setUnreadCount(9)
      alertApi.getUnreadCount.mockResolvedValue(response)
      await wrapper.vm.fetchUnreadCount()
      expect(store.unreadAlertCount).toBe(9)
      expect(store.systemHealth).toBe('degraded')
      wrapper.unmount()
    }
  )

  it('normalizes legacy numeric strings before writing shared state', async () => {
    alertApi.getUnreadCount.mockResolvedValue({ count: '12' })
    const wrapper = await mountLayout()
    expect(useAppStore().unreadAlertCount).toBe(12)
    wrapper.unmount()
  })
})
