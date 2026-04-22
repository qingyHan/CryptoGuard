import { createRouter, createWebHistory } from 'vue-router'
import { getUserProfile } from '@/api/auth'

const routes = [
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
        path: '/dashboard',
        name: 'Dashboard',
        component: () => import('@/views/Dashboard_Optimized.vue'),
        meta: { title: '仪表盘', icon: 'DataAnalysis' }
      },
      {
        path: '/market',
        name: 'Market',
        component: () => import('@/views/Market.vue'),
        meta: { title: '市场数据', icon: 'TrendCharts' }
      },
      {
        path: '/alerts',
        name: 'Alerts',
        component: () => import('@/views/Alerts.vue'),
        meta: { title: '预警管理', icon: 'BellFilled' }
      },
      {
        path: '/arbitrage',
        name: 'ArbitrageWorkbench',
        component: () => import('@/views/ArbitrageWorkbench.vue'),
        meta: { title: '套利监控', icon: 'TrendCharts' }
      },
      {
        path: '/strategies',
        name: 'Strategies',
        component: () => import('@/views/Strategies.vue'),
        meta: { title: '策略配置', icon: 'Setting' }
      },
      {
        path: '/analysis',
        name: 'Analysis',
        component: () => import('@/views/Analysis.vue'),
        meta: { title: '数据分析', icon: 'PieChart' }
      },
      {
        path: '/dq-quarantine',
        name: 'DqQuarantineWorkbench',
        component: () => import('@/views/DqQuarantineWorkbench.vue'),
        meta: { title: 'DQ隔离', icon: 'WarningFilled' }
      },
      {
        path: '/backtest',
        name: 'Backtest',
        component: () => import('@/views/Backtest.vue'),
        meta: { title: '策略回测', icon: 'Histogram' }
      },
      {
        path: '/symbol-management',
        name: 'SymbolManagement',
        component: () => import('@/views/SymbolManagement.vue'),
        meta: { title: '交易对管理', icon: 'Coin' }
      },
      {
        path: '/storage-governance',
        name: 'StorageGovernance',
        component: () => import('@/views/StorageGovernance.vue'),
        meta: { title: '存储治理', icon: 'DataLine' }
      },
      {
        path: '/data-lineage',
        name: 'DataLineage',
        component: () => import('@/views/DataLineage.vue'),
        meta: { title: '数据血缘', icon: 'Share' }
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

router.beforeEach((to, from, next) => {
  const token = localStorage.getItem('access_token') || localStorage.getItem('token')
  if (to.meta?.public) {
    if (to.path === '/login' && token) {
      next('/dashboard')
      return
    }
    next()
    return
  }
  if (!token) {
    next({ path: '/login', query: { redirect: to.fullPath } })
    return
  }

  if (to.path === '/symbol-management') {
    const profile = getUserProfile()
    const roles = Array.isArray(profile?.roles) ? profile.roles : []
    const isAdmin = roles.some(role => String(role).toUpperCase() === 'ROLE_ADMIN')
    if (!isAdmin) {
      next('/dashboard')
      return
    }
  }

  if (to.path === '/storage-governance') {
    const profile = getUserProfile()
    const roles = Array.isArray(profile?.roles) ? profile.roles : []
    const allowed = roles.some(role => {
      const normalized = String(role).toUpperCase()
      return normalized === 'ROLE_ADMIN' || normalized === 'ROLE_OPS'
    })
    if (!allowed) {
      next('/dashboard')
      return
    }
  }
  next()
})

export default router
