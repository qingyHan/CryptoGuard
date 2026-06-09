<template>
  <el-container class="layout-container">
    <!-- 侧边栏 -->
    <el-aside
      :width="isCollapsed ? '64px' : '200px'"
      class="layout-aside"
    >
      <div
        class="logo"
        :class="{ collapsed: isCollapsed }"
      >
        <div class="logo-icon">
          <svg
            viewBox="0 0 40 40"
            width="24"
            height="24"
            fill="none"
          >
            <defs>
              <linearGradient
                id="logoMarkGrad"
                x1="0"
                y1="0"
                x2="1"
                y2="1"
              >
                <stop
                  offset="0"
                  stop-color="#60a5fa"
                />
                <stop
                  offset="1"
                  stop-color="#f5a524"
                />
              </linearGradient>
            </defs>
            <!-- 盾牌（Guard）轮廓 -->
            <path
              d="M20 3 L33 9.5 V20 C33 28.4 27.2 34.7 20 37 C12.8 34.7 7 28.4 7 20 V9.5 Z"
              fill="none"
              stroke="url(#logoMarkGrad)"
              stroke-width="2"
              stroke-linejoin="round"
            />
            <!-- 内部行情信号折线 -->
            <polyline
              points="11,22.5 15,22.5 17.5,15 21,26 24,19.5 29,19.5"
              fill="none"
              stroke="url(#logoMarkGrad)"
              stroke-width="2.2"
              stroke-linejoin="round"
              stroke-linecap="round"
            />
            <!-- 异常检测节点（琥珀） -->
            <circle
              cx="17.5"
              cy="15"
              r="2"
              fill="#f5a524"
            />
          </svg>
        </div>
        <transition name="fade">
          <div
            v-if="!isCollapsed"
            class="logo-text"
          >
            <span class="logo-title">CryptoGuard</span>
            <span class="logo-subtitle">智能预警平台</span>
          </div>
        </transition>
      </div>

      <div class="menu-section">
        <el-menu
          :default-active="activeMenu"
          :router="true"
          :collapse="isCollapsed"
          background-color="transparent"
          text-color="rgba(255,255,255,0.65)"
          active-text-color="#fff"
          :collapse-transition="false"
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
      <div
        v-if="!isCollapsed"
        class="system-status"
      >
        <div
          class="status-dot"
          :class="systemHealthClass"
        />
        <span class="status-text">{{ systemHealthText }}</span>
      </div>
    </el-aside>

    <!-- 主内容区 -->
    <el-container class="main-container">
      <!-- 头部 -->
      <el-header class="layout-header">
        <div class="header-left">
          <el-button
            class="collapse-btn"
            text
            @click="toggleCollapse"
          >
            <el-icon :size="20">
              <component :is="isCollapsed ? Expand : Fold" />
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
          <div class="header-time">
            <el-icon><Clock /></el-icon>
            <span>{{ currentTime }}</span>
          </div>
          <el-tooltip
            content="预警消息"
            placement="bottom"
          >
            <el-badge
              :value="unreadCount"
              :hidden="unreadCount === 0"
              class="badge-item"
            >
              <div
                class="icon-btn"
                @click="goToAlerts"
              >
                <el-icon :size="18">
                  <BellFilled />
                </el-icon>
              </div>
            </el-badge>
          </el-tooltip>
          <div class="user-info">
            <el-avatar
              :size="36"
              class="user-avatar"
            >
              <el-icon><User /></el-icon>
            </el-avatar>
            <span class="user-name">{{ userName }}</span>
            <el-tooltip
              content="退出登录"
              placement="bottom"
            >
              <div
                class="icon-btn"
                @click="handleLogout"
              >
                <el-icon :size="16">
                  <SwitchButton />
                </el-icon>
              </div>
            </el-tooltip>
          </div>
        </div>
      </el-header>

      <GlobalRealtimeBanner />

      <!-- 主体内容 -->
      <el-main class="layout-main">
        <router-view v-slot="{ Component }">
          <transition
            name="fade-slide"
            mode="out-in"
          >
            <component :is="Component" />
          </transition>
        </router-view>
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, ref, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import GlobalRealtimeBanner from '@/components/GlobalRealtimeBanner.vue'
import { useAppStore } from '@/stores'
import { useWebSocket } from '@/composables/useWebSocket'
import { getUnreadCount } from '@/api/alert'
import { logout, fetchMe, getUserProfile } from '@/api/auth'
import { formatMonthDayTime } from '@/utils/datetime'
import {
  BellFilled,
  Clock,
  Coin,
  DataAnalysis,
  DataLine,
  Expand,
  Fold,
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
const { connected: wsConnected, connect: wsConnect, disconnect: wsDisconnect } = useWebSocket()

// Use Pinia store as single source of truth
const unreadCount = computed(() => appStore.unreadAlertCount)
const systemHealth = computed(() => appStore.systemHealth)

const isCollapsed = ref(false)
const currentTime = ref('')
const userName = ref('Admin')
const userRoles = ref([])

const allMenuRoutes = [
  {
    path: '/dashboard',
    meta: { title: '仪表盘', icon: DataAnalysis }
  },
  {
    path: '/market',
    meta: { title: '市场数据', icon: TrendCharts }
  },
  {
    path: '/alerts',
    meta: { title: '预警管理', icon: BellFilled }
  },
  {
    path: '/arbitrage',
    meta: { title: '套利监控', icon: TrendCharts }
  },
  {
    path: '/strategies',
    meta: { title: '策略配置', icon: Setting }
  },
  {
    path: '/analysis',
    meta: { title: '数据分析', icon: PieChart }
  },
  {
    path: '/dq-quarantine',
    meta: { title: 'DQ隔离', icon: WarningFilled }
  },
  {
    path: '/backtest',
    meta: { title: '策略回测', icon: Histogram }
  },
  {
    path: '/symbol-management',
    meta: { title: '交易对管理', icon: Coin }
  },
  {
    path: '/storage-governance',
    meta: { title: '存储治理', icon: DataLine }
  },
  {
    path: '/data-lineage',
    meta: { title: '数据血缘', icon: Share }
  }
]

const isAdmin = computed(() => userRoles.value.some(role => String(role).toUpperCase() === 'ROLE_ADMIN'))
const isOps = computed(() => userRoles.value.some(role => String(role).toUpperCase() === 'ROLE_OPS'))
const menuRoutes = computed(() => allMenuRoutes.filter(item => {
  if (item.path === '/symbol-management') {
    return isAdmin.value
  }
  if (item.path === '/storage-governance') {
    return isAdmin.value || isOps.value
  }
  return true
}))

const activeMenu = computed(() => route.path)
const currentPageTitle = computed(() => route.meta?.title || '概览')
const currentEyebrow = computed(() => route.meta?.eyebrow || '')

const systemHealthClass = computed(() => ({
  'healthy': systemHealth.value === 'healthy',
  'warning': systemHealth.value === 'warning' || systemHealth.value === 'degraded',
  'error': systemHealth.value === 'error' || systemHealth.value === 'offline'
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
  isCollapsed.value = !isCollapsed.value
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
  try { await logout() } catch (e) { /* 忽略服务端登出错误 */ }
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
    const count = typeof result === 'number' ? result : (result?.count || 0)
    appStore.setUnreadCount(count)
    appStore.systemHealth = 'healthy'
  } catch (error) {
    console.error('Failed to fetch unread count:', error)
    appStore.setUnreadCount(0)
    appStore.systemHealth = 'warning'
  }
}

const loadCurrentUser = async () => {
  try {
    const cached = getUserProfile()
    if (cached?.displayName || cached?.username) {
      userName.value = cached.displayName || cached.username
      userRoles.value = Array.isArray(cached.roles) ? cached.roles : []
    }

    const profile = await fetchMe()
    userName.value = profile?.displayName || profile?.username || 'Admin'
    userRoles.value = Array.isArray(profile?.roles) ? profile.roles : userRoles.value
  } catch (error) {
    userName.value = 'Admin'
    userRoles.value = []
  }
}

let timeInterval = null
let refreshInterval = null

onMounted(() => {
  loadCurrentUser()
  updateTime()
  fetchUnreadCount()
  wsConnect() // Initialize WebSocket connection
  timeInterval = setInterval(updateTime, 1000)
  refreshInterval = setInterval(fetchUnreadCount, 30000)
})

onUnmounted(() => {
  if (timeInterval) clearInterval(timeInterval)
  if (refreshInterval) clearInterval(refreshInterval)
  wsDisconnect()
})
</script>

<style scoped lang="scss">
.layout-container {
  height: 100vh;
  background: #0f1419;
}

.layout-aside {
  background: #1a1f2e;
  overflow: hidden !important;
  transition: width 0.3s cubic-bezier(0.4, 0, 0.2, 1);
  display: flex;
  flex-direction: column;
  border-right: 1px solid rgba(255, 255, 255, 0.08);
  scrollbar-width: none !important;
  -ms-overflow-style: none !important;

  &::-webkit-scrollbar {
    display: none !important;
    width: 0 !important;
    height: 0 !important;
  }

  * {
    scrollbar-width: none !important;
    -ms-overflow-style: none !important;

    &::-webkit-scrollbar {
      display: none !important;
      width: 0 !important;
      height: 0 !important;
    }
  }
}

.logo {
  height: 64px;
  display: flex;
  align-items: center;
  padding: 0 16px;
  gap: 12px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.06);
  transition: all 0.3s ease;
}

.logo.collapsed {
  justify-content: center;
  padding: 0;
}

.logo-icon {
  width: 40px;
  height: 40px;
  min-width: 40px;
  border-radius: 11px;
  /* 玻璃质感托盘：深色渐变 + 蓝→琥珀描边，衬托渐变盾牌标 */
  background:
    radial-gradient(120% 120% at 30% 20%, rgba(96, 165, 250, 0.22), transparent 60%),
    linear-gradient(135deg, rgba(37, 99, 235, 0.18), rgba(245, 165, 36, 0.10));
  border: 1px solid rgba(255, 255, 255, 0.12);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  box-shadow:
    0 4px 14px rgba(37, 99, 235, 0.28),
    inset 0 1px 0 rgba(255, 255, 255, 0.10);
  transition: box-shadow 0.3s ease, transform 0.3s ease;
}

.logo:hover .logo-icon {
  transform: translateY(-1px);
  box-shadow:
    0 6px 18px rgba(245, 165, 36, 0.28),
    inset 0 1px 0 rgba(255, 255, 255, 0.14);
}

.logo-icon svg {
  width: 26px;
  height: 26px;
  filter: drop-shadow(0 0 5px rgba(96, 165, 250, 0.35));
}

.logo-text {
  display: flex;
  flex-direction: column;
  overflow: hidden;
  white-space: nowrap;
}

.logo-title {
  font-family: var(--font-display);
  font-size: 18px;
  font-weight: 700;
  color: #ffffff;
  letter-spacing: 0.3px;
}

.logo-subtitle {
  font-size: 11px;
  color: rgba(255, 255, 255, 0.5);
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
.el-menu--collapse {
  width: 100% !important;
}

.el-menu--collapse .el-menu-item {
  justify-content: center !important;
  padding: 0 !important;
}

.el-menu--collapse .el-menu-item .el-icon {
  margin: 0 !important;
}

.menu-item-custom {
  margin-bottom: 4px;
  border-radius: 8px;
  transition: all 0.3s;
}

.menu-item-custom:hover {
  background: rgba(59, 130, 246, 0.1) !important;
}

.menu-item-custom.is-active {
  background: rgba(59, 130, 246, 0.15) !important;
  color: #fff !important;
  border-left: 3px solid #3b82f6;
}

.system-status {
  padding: 16px 20px;
  border-top: 1px solid rgba(255, 255, 255, 0.06);
  display: flex;
  align-items: center;
  gap: 10px;
}

.status-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  animation: pulse 2s infinite;
}

.status-dot.healthy {
  background: #10b981;
  box-shadow: 0 0 8px rgba(16, 185, 129, 0.6);
}

.status-dot.warning {
  background: #f59e0b;
  box-shadow: 0 0 8px rgba(245, 158, 11, 0.6);
}

.status-dot.error {
  background: #ef4444;
  box-shadow: 0 0 8px rgba(239, 68, 68, 0.6);
}

.status-text {
  font-size: 12px;
  color: rgba(255, 255, 255, 0.5);
}

@keyframes pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.5; }
}

.main-container {
  background: #f8fafc;
}

.layout-header {
  background: #fff;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 24px;
  height: 64px;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.05);
  border-bottom: 1px solid #e2e8f0;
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
  color: #64748b;
  transition: all 0.2s;
}

.collapse-btn:hover {
  background: #f1f5f9;
  color: #334155;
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
  background: #f1f5f9;
  border-radius: 8px;
  font-size: 13px;
  color: #64748b;
  font-family: 'SF Mono', Monaco, monospace;
}

.icon-btn {
  width: 36px;
  height: 36px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  color: #64748b;
  transition: all 0.2s;
  background: #f8fafc;
}

.icon-btn:hover {
  background: #f1f5f9;
  color: #3b82f6;
}

.user-info {
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
  padding: 6px 12px 6px 6px;
  border-radius: 10px;
  transition: all 0.2s;
}

.user-info:hover {
  background: #f1f5f9;
}

.user-avatar {
  background: #3b82f6;
}

.user-name {
  font-size: 14px;
  font-weight: 500;
  color: #334155;
}

.layout-main {
  background: #f5f7fa;
  padding: 24px;
  overflow: auto;
}

/* 动画 */
.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.3s ease;
}

.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}

.fade-slide-enter-active,
.fade-slide-leave-active {
  transition: all 0.3s ease;
}

.fade-slide-enter-from {
  opacity: 0;
  transform: translateY(10px);
}

.fade-slide-leave-to {
  opacity: 0;
  transform: translateY(-10px);
}

/* 菜单样式覆盖 */
:deep(.el-menu) {
  border: none;
}

:deep(.el-menu--collapse) {
  width: 64px;
}

:deep(.el-menu-item) {
  height: 44px;
  line-height: 44px;
  font-size: 14px;
}

:deep(.el-menu--collapse .el-menu-item) {
  padding: 0 !important;
  justify-content: center;
}

/* Badge样式 */
:deep(.el-badge__content) {
  background: linear-gradient(135deg, #ef4444 0%, #dc2626 100%);
  border: none;
}

/* 下拉菜单样式 */
:deep(.el-dropdown-menu__item) {
  display: flex;
  align-items: center;
  gap: 8px;
}

/* 响应式 */
@media (max-width: 768px) {
  .layout-aside {
    position: fixed;
    z-index: 1000;
    height: 100vh;
  }

  .header-time {
    display: none;
  }

  .user-name {
    display: none;
  }
}

@media (max-width: 1200px) {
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
</style>
