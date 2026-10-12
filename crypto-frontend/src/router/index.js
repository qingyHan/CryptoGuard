import { createRouter, createWebHistory } from 'vue-router'
import { getUserProfile, fetchMe, restoreDevelopmentDemoSession } from '@/api/auth'
import { ensureAccessToken, getAccessToken } from '@/utils/request'
export { canAccessRouteMeta } from './routeAccess'
import { canAccessRouteMeta } from './routeAccess'

// 冷启动 profile 缓存预热标记：首次访问受保护页前 fetchMe 一次。
// 后续路由切换若仍有 access token 则跳过；token 失效由 request.js 401 单飞处理。
let coldStartProfileWarmed = false
async function warmProfileIfNeeded() {
  if (coldStartProfileWarmed) return
  if (getUserProfile() != null) {
    coldStartProfileWarmed = true
    return
  }
  if (!getAccessToken()) {
    return
  }
  try {
    await fetchMe()
  } catch (_) {
    // 失败留给 401 拦截器处理
  } finally {
    coldStartProfileWarmed = true
  }
}

export const routes = [
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/Login.vue'),
    meta: { public: true }
  },
  {
    path: '/register',
    name: 'Register',
    component: () => import('@/views/Register.vue'),
    meta: { public: true }
  },
  {
    path: '/',
    name: 'Layout',
    component: () => import('@/views/Layout.vue'),
    redirect: '/dashboard',
    children: [
      {
        path: 'settings',
        name: 'Settings',
        component: () => import('@/views/Settings.vue'),
        meta: { title: '系统与设置', icon: 'Setting', navigation: 'footer' }
      },
      // route.meta 字段约定：
      // title       —— 中文页面标题（顶栏 + PageShell 共享）
      // eyebrow     —— 英文模块标识（小型大写显示，如 "MARKET"）
      // description —— 一句话页面意图，用于 PageShell description 槽
      // icon        —— 侧栏图标
      // navigationGroup —— 任务导航分组；菜单在权限过滤后派生
      // module      —— 顶层模块归类，用于将来面包屑分组（可选）
      // roles       —— 前端 UX 级角色守卫；真实权限仍以后端接口校验为准
      {
        path: 'dashboard',
        name: 'Dashboard',
        component: () => import('@/views/Dashboard.vue'),
        meta: {
          title: '运行总览',
          navigationGroup: '观察',
          eyebrow: 'OVERVIEW',
          description: '实时管道健康度、核心市场指标与最新预警态势的一站式驾驶舱。',
          icon: 'DataAnalysis'
        }
      },
      {
        path: 'market',
        name: 'Market',
        component: () => import('@/views/Market.vue'),
        meta: {
          title: '行情中心',
          navigationGroup: '观察',
          eyebrow: 'MARKET',
          description: '多源融合行情、K 线、价差与信任度评分，跨交易所一致视角。',
          icon: 'TrendCharts'
        }
      },
      {
        path: 'alerts',
        name: 'Alerts',
        component: () => import('@/views/Alerts.vue'),
        meta: {
          title: '预警管理',
          navigationGroup: '调查',
          eyebrow: 'ALERTS',
          description: '聚合、分发与协同处置异常事件，含 Why-Engine 智能追因。',
          icon: 'BellFilled'
        }
      },
      {
        path: 'copilot',
        name: 'Copilot',
        component: () => import('@/views/Copilot.vue'),
        meta: {
          title: '智能研判',
          navigationGroup: '调查',
          eyebrow: 'COGNITION',
          description: '跨行情、预警、套利、数据质量与运行态的只读证据研判工作台。',
          icon: 'Cpu',
          module: 'cognition'
        }
      },
      {
        path: 'arbitrage',
        name: 'ArbitrageWorkbench',
        component: () => import('@/views/ArbitrageWorkbench.vue'),
        meta: {
          title: '套利监控',
          navigationGroup: '观察',
          eyebrow: 'ARBITRAGE',
          description: '跨所价差追踪、机会评估与执行护栏配置。',
          icon: 'TrendCharts'
        }
      },
      {
        path: 'strategies',
        name: 'Strategies',
        component: () => import('@/views/Strategies.vue'),
        meta: {
          title: '策略配置',
          navigationGroup: '验证',
          eyebrow: 'STRATEGIES',
          description: '管理预警与交易策略的参数、阈值与生命周期。',
          icon: 'Setting'
        }
      },
      {
        path: 'analysis',
        name: 'Analysis',
        component: () => import('@/views/Analysis.vue'),
        meta: {
          title: '深度分析',
          navigationGroup: '调查',
          eyebrow: 'ANALYSIS',
          description: '技术指标、模型信号、漂移监测与多时框共振的协同分析台。',
          icon: 'PieChart'
        }
      },
      {
        path: 'dq-quarantine',
        name: 'DqQuarantineWorkbench',
        component: () => import('@/views/DqQuarantineWorkbench.vue'),
        meta: {
          title: '质量隔离台',
          navigationGroup: '数据与运行',
          eyebrow: 'DATA QUALITY',
          description: '受质疑数据点的隔离、诊断与处置闭环（DQ Quarantine）。',
          icon: 'WarningFilled'
        }
      },
      {
        path: 'backtest',
        name: 'Backtest',
        component: () => import('@/views/Backtest.vue'),
        meta: {
          title: '策略回测',
          navigationGroup: '验证',
          eyebrow: 'BACKTEST',
          description: '基于历史数据复现策略表现，评估收益、回撤与稳健性。',
          icon: 'Histogram'
        }
      },
      {
        path: 'paper-trading',
        name: 'PaperTrading',
        component: () => import('@/views/PaperTrading.vue'),
        meta: {
          title: '模拟盘',
          navigationGroup: '验证',
          eyebrow: 'PAPER TRADING',
          description: '以实时 Bar 驱动回测撮合口径，跟踪持仓、成交与绩效。',
          icon: 'Histogram'
        }
      },
      {
        path: 'symbol-management',
        name: 'SymbolManagement',
        component: () => import('@/views/SymbolManagement.vue'),
        meta: {
          title: '交易对管理',
          navigationGroup: '数据与运行',
          eyebrow: 'SYMBOLS',
          description: '采集源映射、状态切换、候选池审核与批量同步。',
          icon: 'Coin',
          roles: ['ROLE_ADMIN']
        }
      },
      {
        path: 'storage-governance',
        name: 'StorageGovernance',
        component: () => import('@/views/StorageGovernance.vue'),
        meta: {
          title: '存储治理',
          navigationGroup: '数据与运行',
          eyebrow: 'STORAGE',
          description: '查看 ClickHouse 表占用、保留策略与定期清理任务。',
          icon: 'DataLine',
          roles: ['ROLE_ADMIN', 'ROLE_OPS']
        }
      },
      {
        path: 'data-lineage',
        name: 'DataLineage',
        component: () => import('@/views/DataLineage.vue'),
        meta: {
          title: '数据血缘',
          navigationGroup: '数据与运行',
          eyebrow: 'LINEAGE',
          description: 'ODS→DWD→DWS→ADS 全链路拓扑与质量映射。',
          icon: 'Share'
        }
      }
    ]
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'NotFound',
    component: () => import('@/views/NotFound.vue'),
    meta: { public: true, title: '页面不存在' }
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

export const authenticationGuard = async (to, from, next) => {
  // Vite 本地演示只持久化一个非敏感标记；页面刷新后在路由检查前恢复内存 token。
  // 会话变化后的登录确认不能被开发演示自动恢复跳过。
  if (to.path !== '/login' || to.query?.reason !== 'session-changed') {
    restoreDevelopmentDemoSession()
  }
  let token = getAccessToken()
  if (to.meta?.public) {
    if (to.path === '/login' && token) {
      next('/dashboard')
      return
    }
    next()
    return
  }
  if (!token) {
    // HttpOnly Cookie 对脚本不可见，因此先尝试一次静默续签，再决定是否跳转登录。
    const refreshed = await ensureAccessToken()
    if (!refreshed) {
      next({ path: '/login', query: { redirect: to.fullPath } })
      return
    }
    token = getAccessToken()
  }
  // 首次进入受保护页时预热 profile，避免角色守卫读到空 profile 误跳转
  await warmProfileIfNeeded()

  // 以下基于 localStorage profile 的角色判断仅作 UX gating（提前给出更友好的跳转），
  // 真实权限校验必须由后端接口在每次受保护操作上重新校验，否则可被本地篡改绕过。
  const profile = getUserProfile()
  const roles = Array.isArray(profile?.roles) ? profile.roles : []
  if (!canAccessRouteMeta(to.meta, roles)) {
    next('/dashboard')
    return
  }
  next()
}

router.beforeEach(authenticationGuard)

export default router
