<template>
  <el-container class="layout-container">
    <a class="skip-link" href="#main-content">跳到主要内容</a>

    <!-- 侧边栏 -->
    <el-aside
      id="primary-navigation"
      :width="asideWidth"
      class="layout-aside"
      :class="{ 'is-mobile': isMobile, 'is-mobile-open': mobileNavOpen }"
      :aria-hidden="isMobile && !mobileNavOpen"
      :inert="isMobile && !mobileNavOpen"
      @keydown.esc="closeMobileNav(true)"
    >
      <div class="logo" :class="{ collapsed: navigationCollapsed }">
        <div class="logo-icon">
          <svg viewBox="0 0 40 40" width="24" height="24" fill="none">
            <!-- 盾牌（Guard）轮廓 -->
            <path
              d="M20 3 L33 9.5 V20 C33 28.4 27.2 34.7 20 37 C12.8 34.7 7 28.4 7 20 V9.5 Z"
              fill="none"
              stroke="currentColor"
              stroke-width="2"
              stroke-linejoin="round"
            />
            <!-- 内部行情信号折线 -->
            <polyline
              points="11,22.5 15,22.5 17.5,15 21,26 24,19.5 29,19.5"
              fill="none"
              stroke="currentColor"
              stroke-width="2.2"
              stroke-linejoin="round"
              stroke-linecap="round"
            />
            <!-- 异常检测节点（琥珀） -->
            <circle class="logo-alert-node" cx="17.5" cy="15" r="2" />
          </svg>
        </div>
        <transition name="fade">
          <div v-if="!navigationCollapsed" class="logo-text">
            <span class="logo-title">CryptoGuard</span>
            <span class="logo-subtitle">智能预警平台</span>
          </div>
        </transition>
        <button
          v-if="isMobile"
          ref="mobileCloseButton"
          type="button"
          class="mobile-close-button"
          aria-label="关闭侧边导航"
          @click="closeMobileNav(true)"
        >
          <el-icon :size="18"><CloseBold /></el-icon>
        </button>
      </div>

      <div
        class="menu-section"
        :class="{ 'is-collapsed': navigationCollapsed }"
        tabindex="0"
        aria-label="可滚动主导航区域"
      >
        <nav aria-label="主导航">
          <div v-for="(group, index) in menuGroups" :key="group.name" class="navigation-group">
            <button
              v-if="!navigationCollapsed"
              type="button"
              class="navigation-group-toggle"
              :aria-label="group.name + '导航分组'"
              :aria-expanded="!collapsedGroups.has(group.name)"
              :aria-controls="'navigation-group-' + index"
              @click="toggleNavigationGroup(group.name)"
            >
              <span>{{ group.name }}</span>
              <span aria-hidden="true">{{ collapsedGroups.has(group.name) ? '+' : '−' }}</span>
            </button>
            <ul
              :id="'navigation-group-' + index"
              :hidden="!navigationCollapsed && collapsedGroups.has(group.name)"
            >
              <li v-for="item in group.items" :key="item.path">
                <router-link
                  :to="item.path"
                  class="menu-item-custom"
                  :class="{ 'is-active': activeMenu === item.path }"
                  :aria-label="item.meta.title"
                  :aria-current="activeMenu === item.path ? 'page' : undefined"
                  :title="navigationCollapsed ? item.meta.title : undefined"
                  @click="handleMenuSelect"
                >
                  <el-icon><component :is="item.meta.icon" /></el-icon>
                  <span v-if="!navigationCollapsed">{{ item.meta.title }}</span>
                </router-link>
              </li>
            </ul>
          </div>
        </nav>
      </div>

      <!-- 系统状态指示 -->
      <div v-if="!navigationCollapsed" class="system-status" role="status">
        <div class="status-dot" :class="systemHealthClass" />
        <span class="status-text">{{ systemHealthText }}</span>
      </div>
      <div class="sidebar-account" :class="{ 'is-collapsed': navigationCollapsed }">
        <el-avatar v-if="!navigationCollapsed" :size="24" class="user-avatar">
          <el-icon><User /></el-icon>
        </el-avatar>
        <div v-if="!navigationCollapsed" class="account-identity">
          <span class="user-name" :title="userName">{{ userName }}</span>
          <span v-if="developmentDemo" class="demo-session-badge">LOCAL DEMO</span>
        </div>
        <el-dropdown trigger="click" placement="top-end" @command="handleAccountCommand">
          <button
            type="button"
            class="account-settings"
            :aria-label="'账户设置：' + userName"
            title="账户设置"
          >
            <el-icon :size="18"><Setting /></el-icon>
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="settings" :icon="Setting">系统与设置</el-dropdown-item>
              <el-dropdown-item command="logout" :icon="SwitchButton" divided
                >退出登录</el-dropdown-item
              >
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </el-aside>

    <button
      v-if="isMobile && mobileNavOpen"
      type="button"
      class="mobile-nav-backdrop"
      tabindex="-1"
      aria-hidden="true"
      @click="closeMobileNav(true)"
    />

    <!-- 主内容区 -->
    <el-container
      class="main-container"
      :aria-hidden="isMobile && mobileNavOpen"
      :inert="isMobile && mobileNavOpen"
    >
      <!-- 头部 -->
      <el-header class="layout-header">
        <div class="header-left">
          <el-button
            ref="navigationToggleButton"
            class="collapse-btn"
            text
            :aria-label="navigationToggleLabel"
            :aria-expanded="navigationExpanded"
            aria-controls="primary-navigation"
            @click="toggleCollapse"
          >
            <el-icon :size="20">
              <component :is="navigationToggleIcon" />
            </el-icon>
          </el-button>
          <!-- 全局上下文 breadcrumb：保留模块标识（英文 eyebrow），
               避免与 PageShell 内的中文 H1 重复。统一从 route.meta 取。-->
          <div class="breadcrumb">
            <span v-if="currentEyebrow" class="page-eyebrow">{{ currentEyebrow }}</span>
            <span class="page-title">{{ currentPageTitle }}</span>
          </div>
        </div>
        <div class="header-right">
          <LinkHealthIndicator class="header-health" />
          <el-button
            :icon="Refresh"
            :loading="refreshingMarket"
            aria-label="更新行情"
            title="立即获取最新行情"
            @click="refreshMarketNow"
            >更新</el-button
          >
          <el-tooltip
            :content="unreadRequestFailed ? '未读数获取失败，点击查看预警' : '预警消息'"
            placement="bottom"
          >
            <el-badge
              :value="unreadRequestFailed ? '?' : unreadCount"
              :hidden="!unreadRequestFailed && unreadCount === 0"
              class="badge-item"
            >
              <button
                type="button"
                class="icon-btn"
                :aria-label="unreadRequestFailed ? '查看预警消息：未读数获取失败' : '查看预警消息'"
                @click="goToAlerts"
              >
                <el-icon :size="18">
                  <BellFilled />
                </el-icon>
              </button>
            </el-badge>
          </el-tooltip>
        </div>
      </el-header>

      <GlobalRealtimeBanner />
      <div v-if="headerPriceUnavailable" class="header-price-warning" role="status">
        {{ marketStore.selectedSymbol }} 行情快照请求失败；已有数据保留原始时间，可点击“更新”重试。
      </div>

      <!-- 主体内容 -->
      <!-- 路由出口：使用最朴素的 <router-view/>，由 vue-router 直接驱动组件切换。
           之前包了 <transition mode="out-in">，在异步路由组件下会出现“离场过渡未完成→
           新视图永不挂载”的假死（点击导航右侧不刷新，仅刷新页面才生效）。入场淡入改为
           PageShell 自身的 CSS animation 实现，与路由切换解耦，不会再阻塞视图挂载。 -->
      <el-main id="main-content" ref="mainContent" class="layout-main" tabindex="-1">
        <div v-show="route.name !== 'Copilot'" ref="routeWorkspace" class="route-workspace">
          <router-view />
        </div>
        <CopilotWorkspace
          v-if="copilotOpened"
          :docked="route.name !== 'Copilot'"
          :dock-available="dockAvailable"
        />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, ref, onMounted, onUnmounted, watch, nextTick, defineAsyncComponent } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { canAccessRouteMeta } from '@/router/routeAccess'
import GlobalRealtimeBanner from '@/components/layout/GlobalRealtimeBanner.vue'
import { useCopilotLaunchStore } from '@/features/copilot/stores/copilotLaunch'
import LinkHealthIndicator from '@/components/layout/LinkHealthIndicator.vue'
import { useAppStore, useMarketStore } from '@/stores'
import { useWebSocket } from '@/composables/useWebSocket'
import { provide, shallowRef } from 'vue'
import { getMarketPrice } from '@/api/market'
import { subscribeToPriceUpdate } from '@/utils/websocket'
import { getUnreadCount } from '@/api/alert'
import { parseUnreadCount } from '@/utils/unreadCountResponse'
import { getDataFlowOverview, getSourceHealth } from '@/api/monitor'
import { logout, fetchMe, getUserProfile, isDevelopmentDemoSession } from '@/api/auth'
import { devError } from '@/utils/devLog'
import {
  Refresh,
  BellFilled,
  Coin,
  Cpu,
  DataAnalysis,
  DataLine,
  Expand,
  Fold,
  CloseBold,
  Histogram,
  PieChart,
  Share,
  Setting,
  SwitchButton,
  TrendCharts,
  User,
  WarningFilled
} from '@element-plus/icons-vue'

// 仅在首次打开助手时加载聊天代码，实例随后跟随应用壳生命周期。
const CopilotWorkspace = defineAsyncComponent(
  () => import('@/features/copilot/CopilotWorkspace.vue')
)
const route = useRoute()
const copilotLaunchStore = useCopilotLaunchStore()
const copilotOpened = ref(route.name === 'Copilot')
watch(
  () => route.name,
  (name) => {
    if (name === 'Copilot') copilotOpened.value = true
  }
)
const router = useRouter()
const appStore = useAppStore()
const { connect: wsConnect, disconnect: wsDisconnect } = useWebSocket()
const mainContent = ref(null)
const dockAvailable = ref(false)
let workspaceObserver = null
const routeWorkspace = ref(null)
const marketStore = useMarketStore()
const pageRefresh = shallowRef(null)
provide('pageRefresh', pageRefresh)
const refreshingMarket = ref(false)
let priceSubscription = null
let priceFallbackTimer = null
let priceRequest = null
const headerPriceUnavailable = ref(false)
let layoutDisposed = false
let healthRequest = null
const unreadRequestFailed = ref(false)
let unreadRequestSequence = 0
const refreshSystemHealth = () => {
  if (healthRequest) return healthRequest
  healthRequest = Promise.all([
    getDataFlowOverview({ errorFeedback: 'inline' })
      .then((data) => {
        if (layoutDisposed) return
        appStore.updateServiceStatus('api', unreadRequestFailed.value ? 'warning' : 'healthy')
        for (const service of ['kafka', 'flink', 'clickhouse']) {
          const status = String(data?.[service]?.status || 'UNKNOWN').toUpperCase()
          appStore.updateServiceStatus(
            service,
            status === 'RUNNING'
              ? 'healthy'
              : status === 'UNKNOWN' || status === 'STARTING'
                ? 'unknown'
                : 'warning'
          )
        }
      })
      .catch((error) => {
        devError('获取全局系统状态失败:', error)
        if (!layoutDisposed) appStore.updateServiceStatus('api', 'error')
      }),
    getSourceHealth([], { errorFeedback: 'inline' })
      .then((data) => {
        if (layoutDisposed) return
        // 与源心跳的 180 秒过期门槛对齐；收到响应不等于其中的快照仍然新鲜。
        const updatedAt = typeof data?.updatedAt === 'number' ? data.updatedAt : Number.NaN
        const age = Date.now() - updatedAt
        const fresh = Number.isFinite(age) && updatedAt > 0 && age >= 0 && age <= 180000
        const status = String(data?.status || 'UNKNOWN').toUpperCase()
        appStore.updateServiceStatus(
          'sources',
          !fresh
            ? 'unknown'
            : status === 'HEALTHY'
              ? 'healthy'
              : status === 'DEGRADED'
                ? 'warning'
                : 'unknown'
        )
      })
      .catch((error) => {
        devError('获取全局行情源状态失败:', error)
        if (!layoutDisposed) appStore.updateServiceStatus('sources', 'error')
      })
  ]).finally(() => {
    healthRequest = null
  })
  return healthRequest
}
const refreshHeaderPrice = () => {
  if (priceRequest) return priceRequest
  const symbol = marketStore.selectedSymbol
  priceRequest = getMarketPrice(symbol, 'fused', [], { errorFeedback: 'inline' })
    .then((data) => {
      // request.js 返回完整信封；行情字段位于 data 内。统一解包后再写入共享状态，
      // 否则顶部只能看到“已收到”却拿不到 sourceEventTimes，错误显示“时间未知”。
      const payload = data?.data && typeof data.data === 'object' ? data.data : data
      if (!layoutDisposed && payload) {
        appStore.updatePrice(symbol, payload)
        if (symbol === marketStore.selectedSymbol) headerPriceUnavailable.value = false
      }
    })
    .catch((error) => {
      devError('更新顶部行情失败:', error)
      if (!layoutDisposed && symbol === marketStore.selectedSymbol) {
        headerPriceUnavailable.value = true
      }
      return false
    })
    .finally(() => {
      priceRequest = null
    })
  return priceRequest
}
const refreshMarketNow = async () => {
  if (refreshingMarket.value) return
  refreshingMarket.value = true
  try {
    const [result] = await Promise.all([refreshHeaderPrice(), pageRefresh.value?.()])
    if (result === false) ElMessage.error('行情更新失败，请检查连接后重试')
  } catch (error) {
    devError('手动更新行情失败:', error)
    ElMessage.error('部分行情更新失败，请稍后重试')
  } finally {
    refreshingMarket.value = false
  }
}
watch([() => marketStore.selectedSymbol, () => appStore.wsConnected], () => {
  headerPriceUnavailable.value = false
  priceSubscription?.unsubscribe()
  const symbol = marketStore.selectedSymbol
  priceSubscription = appStore.wsConnected
    ? subscribeToPriceUpdate(symbol, (data) => {
        if (layoutDisposed || symbol !== marketStore.selectedSymbol) return
        appStore.updatePrice(symbol, data)
        headerPriceUnavailable.value = false
      })
    : null
})

// Use Pinia store as single source of truth
const unreadCount = computed(() => appStore.unreadAlertCount)
const systemHealth = computed(() => appStore.systemHealth)

const isCollapsed = ref(false)
const isMobile = ref(false)
const mobileNavOpen = ref(false)
const mobileCloseButton = ref(null)
const navigationToggleButton = ref(null)
const userName = ref('Admin')
const userRoles = ref([])
const developmentDemo = isDevelopmentDemoSession()

const navigationCollapsed = computed(() => !isMobile.value && isCollapsed.value)
const asideWidth = computed(() => {
  if (isMobile.value) return 'min(280px, calc(100vw - 32px))'
  return isCollapsed.value ? '64px' : '216px'
})
const navigationExpanded = computed(() =>
  isMobile.value ? mobileNavOpen.value : !isCollapsed.value
)
const navigationToggleLabel = computed(() => {
  if (isMobile.value) return mobileNavOpen.value ? '关闭侧边导航' : '打开侧边导航'
  return isCollapsed.value ? '展开侧边导航' : '折叠侧边导航'
})
const navigationToggleIcon = computed(() => {
  if (isMobile.value) return mobileNavOpen.value ? CloseBold : Expand
  return isCollapsed.value ? Expand : Fold
})

// 菜单不再硬编码——从 router meta 单源派生，彻底消除
// 侧栏与页面标题漂移（历史：路由"运行总览/行情中心" vs 菜单"仪表盘/市场数据"）。
// icon 由 meta.icon 字符串映射到组件；roles 复用 meta.roles 做 UX 级过滤。
const iconMap = {
  DataAnalysis,
  TrendCharts,
  BellFilled,
  Cpu,
  Setting,
  PieChart,
  WarningFilled,
  Histogram,
  Coin,
  DataLine,
  Share
}

const menuRoutes = computed(() => {
  const layoutRoute = router.options?.routes?.find((r) => r.name === 'Layout')
  const children = Array.isArray(layoutRoute?.children) ? layoutRoute.children : []
  return children
    .filter((item) => item.meta?.navigation !== 'footer')
    .filter((item) => canAccessRouteMeta(item.meta, userRoles.value))
    .map((item) => ({
      path: `/${item.path}`,
      meta: {
        title: item.meta?.title || item.path,
        navigationGroup: item.meta?.navigationGroup || '其他',
        icon: iconMap[item.meta?.icon] || DataAnalysis,
        roles: item.meta?.roles
      }
    }))
})

// 先按权限过滤，再由路由元数据分组，不维护第二份菜单或显示空分组。
const menuGroups = computed(() => {
  const groups = new Map()
  for (const item of menuRoutes.value) {
    const name = item.meta.navigationGroup
    if (!groups.has(name)) groups.set(name, { name, items: [] })
    groups.get(name).items.push(item)
  }
  return [...groups.values()]
})
// 折叠状态只由用户操作修改，行情刷新不重置导航。
const collapsedGroups = ref(new Set())
const toggleNavigationGroup = (name) => {
  if (collapsedGroups.value.has(name)) collapsedGroups.value.delete(name)
  else collapsedGroups.value.add(name)
}
// 从页面快捷入口进入新路由时显露当前位置，不重置其他分组的折叠选择。
watch(
  () => route.path,
  (path) => {
    const group = menuGroups.value.find((item) => item.items.some((entry) => entry.path === path))
    if (group) collapsedGroups.value.delete(group.name)
  }
)

const activeMenu = computed(() => route.path)
const currentPageTitle = computed(() => route.meta?.title || '概览')
const currentEyebrow = computed(() => route.meta?.eyebrow || '')

const systemHealthClass = computed(() => ({
  healthy: systemHealth.value === 'healthy',
  warning: systemHealth.value === 'warning' || systemHealth.value === 'degraded',
  error: systemHealth.value === 'error' || systemHealth.value === 'offline'
}))

const systemHealthText = computed(() => {
  const texts = {
    healthy: '已监测链路正常',
    warning: '部分链路异常',
    degraded: '部分链路异常',
    error: '服务连接异常',
    offline: '服务连接异常'
  }
  return texts[systemHealth.value] || '系统状态待确认'
})

const toggleCollapse = () => {
  if (isMobile.value) {
    if (mobileNavOpen.value) {
      closeMobileNav(true)
    } else {
      mobileNavOpen.value = true
      nextTick(() => mobileCloseButton.value?.focus?.())
    }
    return
  }
  isCollapsed.value = !isCollapsed.value
}

const closeMobileNav = (restoreFocus = false) => {
  mobileNavOpen.value = false
  if (restoreFocus) {
    nextTick(() => navigationToggleButton.value?.$el?.focus?.())
  }
}

const handleMenuSelect = () => {
  closeMobileNav()
}

const goToAlerts = () => {
  router.push('/alerts')
}

const openSettings = () => {
  router.push('/settings')
  if (isMobile.value) closeMobileNav(false)
}

const handleAccountCommand = (command) => {
  if (command === 'settings') openSettings()
  if (command === 'logout') handleLogout()
}

const handleLogout = async () => {
  try {
    await ElMessageBox.confirm('确定要退出登录吗？', '退出确认', {
      confirmButtonText: '退出',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return // 用户取消
  }
  try {
    await logout()
  } catch (e) {
    /* 忽略服务端登出错误 */
  }
  // 认证模块独占资料清理；已卸载的旧壳不能再清除另一标签页的新账号。
  if (layoutDisposed) return
  router.replace('/login')
}

const fetchUnreadCount = async () => {
  const sequence = ++unreadRequestSequence
  try {
    const result = await getUnreadCount({ errorFeedback: 'inline' })
    if (layoutDisposed || sequence !== unreadRequestSequence) return
    const count = parseUnreadCount(result)
    unreadRequestFailed.value = false
    appStore.setUnreadCount(count)
  } catch (error) {
    if (layoutDisposed || sequence !== unreadRequestSequence) return
    devError('Failed to fetch unread count:', error)
    unreadRequestFailed.value = true
    appStore.updateServiceStatus('api', 'warning')
  }
}

const loadCurrentUser = async () => {
  const cached = getUserProfile()
  try {
    if (cached?.displayName || cached?.username) {
      userName.value = cached.displayName || cached.username
      userRoles.value = Array.isArray(cached.roles) ? cached.roles : []
    }

    const profile = await fetchMe()
    userName.value = profile?.displayName || profile?.username || 'Admin'
    userRoles.value = Array.isArray(profile?.roles) ? profile.roles : userRoles.value
  } catch (error) {
    // 后端不可达时保留已经通过登录或本地演示建立的可信 UI 上下文。
    userName.value = cached?.displayName || cached?.username || 'Admin'
    userRoles.value = Array.isArray(cached?.roles) ? cached.roles : []
  }
}

let refreshInterval = null
let mobileMediaQuery = null

const syncViewportMode = (event) => {
  const matches = typeof event?.matches === 'boolean' ? event.matches : window.innerWidth <= 768
  isMobile.value = matches
  if (!matches) closeMobileNav()
}

const resetMainScroll = () => {
  // 业务页独立滚动，切页重置它而不是窗口；停靠助手的会话滚动位置保持不变。
  nextTick(() => {
    const element = routeWorkspace.value
    if (!element) return
    const reset = () => {
      element.scrollTop = 0
      element.scrollLeft = 0
    }
    reset()
    requestAnimationFrame(reset)
  })
}

watch(
  () => route.path,
  () => {
    closeMobileNav()
    resetMainScroll()
  },
  { immediate: true, flush: 'post' }
)

onMounted(() => {
  const workspace = mainContent.value?.$el ?? mainContent.value
  if (workspace && typeof ResizeObserver !== 'undefined') {
    workspaceObserver = new ResizeObserver(([entry]) => {
      // 给业务区保留至少720px，断点同时驱动呈现与键盘焦点恢复。
      dockAvailable.value = entry.contentRect.width > 1200
    })
    workspaceObserver.observe(workspace)
  }
  mobileMediaQuery = window.matchMedia?.('(max-width: 768px)') || null
  syncViewportMode(mobileMediaQuery)
  mobileMediaQuery?.addEventListener?.('change', syncViewportMode)
  loadCurrentUser()
  fetchUnreadCount()
  refreshSystemHealth()
  wsConnect()
  refreshHeaderPrice()
  priceFallbackTimer = setInterval(() => {
    const price = appStore.realtimePrices.get(marketStore.selectedSymbol)
    if (!price?.updatedAt || Date.now() - price.updatedAt > 3000) refreshHeaderPrice()
  }, 3000)
  refreshInterval = setInterval(() => {
    fetchUnreadCount()
    refreshSystemHealth()
  }, 30000)
})

onUnmounted(() => {
  workspaceObserver?.disconnect()
  // 登录壳退出后，不让待消费的私有上下文留给后续账号。
  copilotLaunchStore.pendingContext = null
  layoutDisposed = true
  unreadRequestSequence++
  priceSubscription?.unsubscribe()
  clearInterval(priceFallbackTimer)
  mobileMediaQuery?.removeEventListener?.('change', syncViewportMode)
  if (refreshInterval) clearInterval(refreshInterval)
  wsDisconnect()
})
</script>

<style scoped lang="scss">
.layout-container {
  height: 100vh;
  background: var(--color-nav-bg);
}

.skip-link {
  position: fixed;
  top: var(--space-2);
  left: var(--space-2);
  z-index: var(--z-notification);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-md);
  background: var(--color-bg-card);
  color: var(--color-brand-600);
  box-shadow: var(--shadow-md);
  transform: translateY(calc(-100% - var(--space-4)));
  transition: transform var(--duration-fast) var(--ease-out);
}

.skip-link:focus-visible {
  transform: translateY(0);
}

.layout-aside {
  background: var(--color-nav-bg);
  overflow: hidden;
  transition:
    width var(--duration-slow) var(--ease-in-out),
    transform var(--duration-drawer) var(--ease-out);
  display: flex;
  flex-direction: column;
  border-right: 1px solid var(--color-nav-border);
  scrollbar-width: none;
  -ms-overflow-style: none;

  &::-webkit-scrollbar {
    display: none;
    width: 0;
    height: 0;
  }

  * {
    scrollbar-width: none;
    -ms-overflow-style: none;

    &::-webkit-scrollbar {
      display: none;
      width: 0;
      height: 0;
    }
  }
}

.logo {
  height: 64px;
  flex: 0 0 64px;
  display: flex;
  align-items: center;
  padding: 0 16px;
  gap: 12px;
  border-bottom: 1px solid var(--color-nav-border);
  transition: all var(--duration-slow) ease;
}

.mobile-close-button {
  display: grid;
  flex: 0 0 44px;
  width: 44px;
  height: 44px;
  margin-left: auto;
  padding: 0;
  place-items: center;
  border: 0;
  border-radius: var(--radius-md);
  background: transparent;
  color: var(--color-nav-text);
  cursor: pointer;
  transition: background var(--duration-fast) var(--ease-out);
}

.mobile-close-button:hover {
  background: var(--color-nav-hover);
}

.logo.collapsed {
  justify-content: center;
  padding: 0;
}

.logo-icon {
  width: 40px;
  height: 40px;
  min-width: 40px;
  border-radius: var(--radius-lg);
  background: var(--color-nav-surface);
  border: 1px solid var(--color-nav-border);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  color: var(--color-nav-accent);
  box-shadow: var(--shadow-inner);
}

.logo-icon svg {
  width: 26px;
  height: 26px;
}

.logo-alert-node {
  fill: var(--color-warning);
}

.logo-text {
  display: flex;
  min-width: 0;
  flex: 1 1 auto;
  flex-direction: column;
  overflow: hidden;
  white-space: nowrap;
}

.logo-title {
  font-family: var(--font-display);
  font-size: 18px;
  font-weight: 700;
  color: var(--color-nav-text-strong);
  letter-spacing: 0.3px;
}

.logo-subtitle {
  font-size: 11px;
  color: var(--color-nav-text);
  margin-top: 2px;
}

.menu-section {
  flex: 1;
  padding: 16px 12px;
  overflow-y: auto;
  overflow-x: hidden;
  scrollbar-width: none; /* Firefox */
  -ms-overflow-style: none; /* IE/Edge */

  &::-webkit-scrollbar {
    display: none; /* Chrome/Safari */
  }
}

.menu-item-custom {
  display: flex;
  align-items: center;
  gap: 10px;
  height: 38px;
  padding: 0 12px;
  color: var(--color-nav-text);
  font-size: 14px;
  text-decoration: none;
  margin-bottom: 4px;
  border-radius: 8px;
  transition: all var(--duration-slow);
}

.menu-item-custom.menu-item-custom:hover {
  background: var(--color-nav-hover);
}

.menu-item-custom.menu-item-custom.is-active {
  background: var(--color-nav-active);
  color: var(--color-nav-text-strong);
  box-shadow: inset 3px 0 0 var(--color-nav-accent);
}

.navigation-group ul {
  margin: 0;
  padding: 0;
  list-style: none;
}

.navigation-group-toggle {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  height: 32px;
  padding: 0 12px;
  border: 0;
  background: transparent;
  color: var(--color-nav-text);
  font: inherit;
  font-size: 12px;
  text-align: left;
  cursor: pointer;
}

.menu-section.is-collapsed .menu-item-custom {
  justify-content: center;
  padding: 0;
}

.menu-section.is-collapsed .navigation-group + .navigation-group {
  margin-top: 0;
}

.navigation-group + .navigation-group {
  margin-top: 8px;
}

.system-status {
  flex: 0 0 auto;
  padding: 16px 20px;
  border-top: 1px solid var(--color-nav-border);
  display: flex;
  align-items: center;
  gap: 10px;
}

.status-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  animation: pulse var(--duration-pulse-slow) var(--ease-in-out) infinite;
}

.status-dot.healthy {
  background: var(--color-success);
  box-shadow: 0 0 8px color-mix(in srgb, var(--color-success) 60%, transparent);
}

.status-dot.warning {
  background: var(--color-warning);
  box-shadow: 0 0 8px color-mix(in srgb, var(--color-warning) 60%, transparent);
}

.status-dot.error {
  background: var(--color-danger);
  box-shadow: 0 0 8px color-mix(in srgb, var(--color-danger) 60%, transparent);
}

.status-text {
  font-size: 12px;
  color: var(--color-nav-text);
}

@keyframes pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.5;
  }
}

.main-container {
  background: var(--color-bg-page);
  height: 100%;
  min-width: 0;
  overflow: hidden;
}

.layout-header {
  background: var(--color-bg-card);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 24px;
  height: 64px;
  flex: 0 0 64px;
  box-shadow: var(--shadow-xs);
  border-bottom: 1px solid var(--color-border-base);
}

.header-left {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 16px;
}

.collapse-btn {
  width: 36px;
  height: 36px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--color-text-secondary);
  transition: all var(--duration-base);
}

.collapse-btn:hover {
  background: var(--color-bg-hover);
  color: var(--color-text-primary);
}

.breadcrumb {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

/* 顶部小型大写英文 module 标识，承担"全局位置"角色 */
.page-eyebrow {
  font-family: var(--font-sans);
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.14em;
  color: var(--color-text-tertiary);
  text-transform: uppercase;
  line-height: 1;
}

.page-title {
  white-space: nowrap;
  font-family: var(--font-sans);
  font-size: var(--text-md);
  font-weight: var(--font-weight-semibold);
  color: var(--color-text-primary);
  line-height: 1.2;
}

.header-right {
  display: flex;
  align-items: center;
  gap: 16px;
  min-width: 0;
}

.icon-btn {
  width: 44px;
  height: 44px;
  padding: 0;
  border: 0;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  font: inherit;
  color: var(--color-text-secondary);
  transition: all var(--duration-base);
  background: var(--color-bg-page);
}

.icon-btn:hover {
  background: var(--color-bg-hover);
  color: var(--color-brand-500);
}

.sidebar-account {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
  padding: 4px 10px;
  border-top: 1px solid var(--color-nav-border);
  color: var(--color-nav-text-strong);

  .account-settings {
    display: flex;
    align-items: center;
    gap: 10px;
    width: 44px;
    min-height: 44px;
    padding: 6px;
    border: 0;
    border-radius: var(--radius-md);
    background: transparent;
    color: inherit;
    font: inherit;
    cursor: pointer;
  }

  .account-settings:hover {
    background: var(--color-nav-surface);
  }
  .account-settings:focus-visible {
    outline: 2px solid var(--color-brand-500);
    outline-offset: -2px;
  }
  .user-avatar {
    flex-shrink: 0;
    font-size: 13px;
  }
  .user-name {
    display: block;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    color: inherit;
  }
  .account-identity {
    flex: 1;
    min-width: 0;
  }
  .account-settings {
    justify-content: center;
    color: var(--color-nav-text);
  }
  &.is-collapsed {
    justify-content: center;
  }
}

.demo-session-badge {
  padding: 3px 7px;
  border: 1px solid var(--color-brand-300);
  border-radius: var(--radius-sm);
  background: var(--color-brand-50);
  color: var(--color-brand-700);
  font-family: var(--font-mono);
  font-size: 9px;
  font-weight: var(--font-weight-semibold);
  letter-spacing: 0.08em;
}

.user-avatar {
  background: var(--color-brand-500);
}

.user-name {
  font-size: 12px;
  font-weight: 500;
  color: var(--color-text-primary);
}

.layout-main {
  background: var(--color-bg-page);
  padding: 0;
  display: flex;
  overflow: hidden;
  min-height: 0;
}

.route-workspace {
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow: auto;
}

.header-price-warning {
  padding: var(--space-2) var(--space-5);
  font-size: var(--text-xs);
  color: var(--color-text-secondary);
  background: var(--color-warning-bg);
  border-bottom: 1px solid var(--color-border-light);
}

/* 动画 */
.fade-enter-active,
.fade-leave-active {
  transition: opacity var(--duration-slow) ease;
}

.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}

/* Badge样式 */
:deep(.el-badge__content) {
  background: var(--color-danger);
  border: none;
}

/* 下拉菜单样式 */
:deep(.el-dropdown-menu__item) {
  display: flex;
  align-items: center;
  gap: 8px;
}

/* 响应式：宽规则在前，避免覆盖更窄视口的专用布局。 */
@media (max-width: 1280px) {
  .layout-header {
    padding: 0 14px;
  }

  .page-eyebrow {
    display: none;
  }

  .header-right {
    gap: 10px;
  }
}

@media (max-width: 768px) {
  .layout-aside {
    position: fixed;
    inset: 0 auto 0 0;
    z-index: var(--z-fixed);
    height: 100vh;
    transform: translateX(-100%);
    box-shadow: var(--shadow-xl);
  }

  .layout-aside.is-mobile-open {
    transform: translateX(0);
  }

  .mobile-nav-backdrop {
    position: fixed;
    inset: 0;
    z-index: calc(var(--z-fixed) - 1);
    padding: 0;
    border: 0;
    background: var(--color-bg-overlay);
    cursor: pointer;
  }

  .layout-header {
    height: 56px;
    flex-basis: 56px;
    padding: 0 var(--space-2);
  }

  .header-left,
  .header-right {
    gap: var(--space-1);
  }

  .header-health {
    display: none;
  }

  .layout-main {
    padding: 0;
  }
}

@media (max-height: 760px) {
  .logo {
    height: 56px;
    flex-basis: 56px;
  }

  .menu-section {
    padding-block: var(--space-2);
  }

  .system-status {
    padding-block: var(--space-2);
  }
}
</style>
