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
        <el-menu
          :default-active="activeMenu"
          :router="true"
          :collapse="navigationCollapsed"
          aria-label="主导航"
          background-color="transparent"
          text-color="var(--color-nav-text)"
          active-text-color="var(--color-nav-text-strong)"
          :collapse-transition="false"
          @select="handleMenuSelect"
        >
          <el-menu-item
            v-for="item in menuRoutes"
            :key="item.path"
            :index="item.path"
            class="menu-item-custom"
          >
            <el-icon><component :is="item.meta.icon" /></el-icon>
            <template #title>
              {{ item.meta.title }}
            </template>
          </el-menu-item>
        </el-menu>
      </div>

      <!-- 系统状态指示 -->
      <div v-if="!navigationCollapsed" class="system-status" role="status">
        <div class="status-dot" :class="systemHealthClass" />
        <span class="status-text">{{ systemHealthText }}</span>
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
          <ThemeSwitcher class="header-theme" />
          <div class="header-time">
            <el-icon><Clock /></el-icon>
            <span>{{ currentTime }}</span>
          </div>
          <el-tooltip content="预警消息" placement="bottom">
            <el-badge :value="unreadCount" :hidden="unreadCount === 0" class="badge-item">
              <button type="button" class="icon-btn" aria-label="查看预警消息" @click="goToAlerts">
                <el-icon :size="18">
                  <BellFilled />
                </el-icon>
              </button>
            </el-badge>
          </el-tooltip>
          <div class="user-info">
            <span v-if="developmentDemo" class="demo-session-badge">LOCAL DEMO</span>
            <el-avatar :size="36" class="user-avatar">
              <el-icon><User /></el-icon>
            </el-avatar>
            <span class="user-name">{{ userName }}</span>
            <el-tooltip content="退出登录" placement="bottom">
              <button type="button" class="icon-btn" aria-label="退出登录" @click="handleLogout">
                <el-icon :size="16">
                  <SwitchButton />
                </el-icon>
              </button>
            </el-tooltip>
          </div>
        </div>
      </el-header>

      <GlobalRealtimeBanner />

      <!-- 主体内容 -->
      <!-- 路由出口：使用最朴素的 <router-view/>，由 vue-router 直接驱动组件切换。
           之前包了 <transition mode="out-in">，在异步路由组件下会出现“离场过渡未完成→
           新视图永不挂载”的假死（点击导航右侧不刷新，仅刷新页面才生效）。入场淡入改为
           PageShell 自身的 CSS animation 实现，与路由切换解耦，不会再阻塞视图挂载。 -->
      <el-main id="main-content" ref="mainContent" class="layout-main" tabindex="-1">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, ref, onMounted, onUnmounted, watch, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { canAccessRouteMeta } from '@/router/routeAccess'
import GlobalRealtimeBanner from '@/components/layout/GlobalRealtimeBanner.vue'
import LinkHealthIndicator from '@/components/layout/LinkHealthIndicator.vue'
import ThemeSwitcher from '@/components/layout/ThemeSwitcher.vue'
import { useAppStore } from '@/stores'
import { useWebSocket } from '@/composables/useWebSocket'
import { getUnreadCount } from '@/api/alert'
import { logout, fetchMe, getUserProfile, isDevelopmentDemoSession } from '@/api/auth'
import { formatMonthDayTime } from '@/utils/datetime'
import { devError } from '@/utils/devLog'
import {
  BellFilled,
  Clock,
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

const route = useRoute()
const router = useRouter()
const appStore = useAppStore()
const { connect: wsConnect, disconnect: wsDisconnect } = useWebSocket()
const mainContent = ref(null)

// Use Pinia store as single source of truth
const unreadCount = computed(() => appStore.unreadAlertCount)
const systemHealth = computed(() => appStore.systemHealth)

const isCollapsed = ref(false)
const isMobile = ref(false)
const mobileNavOpen = ref(false)
const mobileCloseButton = ref(null)
const navigationToggleButton = ref(null)
const currentTime = ref('')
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

// [P0-1 修复] 菜单不再硬编码——从 router meta 单源派生，彻底消除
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
    .filter((item) => canAccessRouteMeta(item.meta, userRoles.value))
    .map((item) => ({
      path: `/${item.path}`,
      meta: {
        title: item.meta?.title || item.path,
        icon: iconMap[item.meta?.icon] || DataAnalysis,
        roles: item.meta?.roles
      }
    }))
})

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
    healthy: '系统运行正常',
    warning: '部分服务延迟',
    degraded: '部分服务延迟',
    error: '服务连接异常',
    offline: '服务连接异常'
  }
  return texts[systemHealth.value] || '检测中...'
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
  // [C-08 修复] logout() 内部已通过 clearAuthTokens 清空内存 access + storage refresh；
  // 这里仅清理 user_profile / 历史残留 key（access_token / token 已在 clearAuthTokens 内清除）。
  localStorage.removeItem('user_profile')
  router.replace('/login')
}

const updateTime = () => {
  currentTime.value = formatMonthDayTime(new Date(), { showSeconds: true })
}

const fetchUnreadCount = async () => {
  try {
    const result = await getUnreadCount()
    const count = typeof result === 'number' ? result : result?.count || 0
    appStore.setUnreadCount(count)
  } catch (error) {
    devError('Failed to fetch unread count:', error)
    appStore.setUnreadCount(0)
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

let timeInterval = null
let refreshInterval = null
let mobileMediaQuery = null

const syncViewportMode = (event) => {
  const matches = typeof event?.matches === 'boolean' ? event.matches : window.innerWidth <= 768
  isMobile.value = matches
  if (!matches) closeMobileNav()
}

const resetMainScroll = () => {
  // Element Plus owns the inner scroll container, so vue-router's window
  // scrollBehavior cannot reset it. Without this, a long workbench can leave
  // the next route partially scrolled and make page headers appear unstable.
  nextTick(() => {
    const element = mainContent.value?.$el ?? mainContent.value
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
  mobileMediaQuery = window.matchMedia?.('(max-width: 768px)') || null
  syncViewportMode(mobileMediaQuery)
  mobileMediaQuery?.addEventListener?.('change', syncViewportMode)
  loadCurrentUser()
  updateTime()
  fetchUnreadCount()
  wsConnect() // Initialize WebSocket connection
  timeInterval = setInterval(updateTime, 1000)
  refreshInterval = setInterval(fetchUnreadCount, 30000)
})

onUnmounted(() => {
  mobileMediaQuery?.removeEventListener?.('change', syncViewportMode)
  if (timeInterval) clearInterval(timeInterval)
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

/* 收起时菜单居中 */
.el-menu--collapse.el-menu--collapse {
  width: 100%;
}

.el-menu--collapse .el-menu-item.el-menu-item {
  justify-content: center;
  padding: 0;
}

.el-menu--collapse .el-menu-item.el-menu-item .el-icon {
  margin: 0;
}

.menu-item-custom {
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

.header-time {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  background: var(--color-bg-hover);
  border-radius: 8px;
  font-size: 13px;
  color: var(--color-text-secondary);
  font-family: var(--font-mono);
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

.user-info {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 12px 6px 6px;
  border-radius: 10px;
  transition: all var(--duration-base);
}

.user-info:hover {
  background: var(--color-bg-hover);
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
  font-size: 14px;
  font-weight: 500;
  color: var(--color-text-primary);
}

.layout-main {
  background: var(--color-bg-page);
  padding: 24px;
  overflow: auto;
  min-height: 0;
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

/* 菜单样式覆盖 */
:deep(.el-menu) {
  border: none;
}

.menu-section.is-collapsed :deep(.el-menu--collapse) {
  /* The menu lives inside a section with 12px horizontal padding. A fixed 64px width
     overflowed that 40px content box and moved every icon 12-15px to the right. */
  width: 100%;
}

:deep(.el-menu-item) {
  height: 44px;
  line-height: 44px;
  font-size: 14px;
}

.menu-section.is-collapsed :deep(.el-menu-item) {
  justify-content: center;
}

.menu-section.is-collapsed :deep(.el-menu-tooltip__trigger) {
  /* Element Plus positions the collapsed tooltip trigger against the padded menu
     content box. Move that internal trigger back to the rail origin; its own 20px
     icon inset then lands exactly on the 32px center line without !important. */
  inset-inline-start: -12px;
  inset-inline-end: auto;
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

  .header-time {
    display: none;
  }

  .header-health,
  .demo-session-badge,
  .user-avatar,
  .user-name {
    display: none;
  }

  .user-info {
    gap: 0;
    padding: 0;
  }

  .layout-main {
    padding: var(--space-4);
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

  :deep(.el-menu-item) {
    height: 38px;
    line-height: 38px;
  }

  .system-status {
    padding-block: var(--space-2);
  }
}
</style>
