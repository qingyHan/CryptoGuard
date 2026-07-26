<template>
  <!--
    迁移到 PageShell：
      - title/eyebrow/description 来自 router meta
      - AlertsStatsBar 作为 #meta 槽出现在标题下方
      - 通知路由面板、表格、3 个抽屉都在主体内
  -->
  <PageShell>
    <template #actions>
      <el-button
        type="primary"
        class="alerts-copilot-action"
        :icon="ChatDotRound"
        @click="handleOpenChat"
      >
        智能协同大脑
      </el-button>
    </template>

    <template #meta>
      <AlertsStatsBar
        :ws-connected="wsConnected"
        :ws-reconnecting="wsReconnecting"
        :pagination="pagination"
        :unread-count="unreadCount"
        :today-alerts="todayAlerts"
        :lifecycle-counts="lifecycleCounts"
        :suppressed-count="suppressedCount"
        :severity-counts="severityCounts"
      />
    </template>

    <AlertNotificationRoutingPanel
      :data="notificationOverview"
      @read="markNotificationRead"
      @retry="retryNotificationFailures"
    />

    <AlertsManagementCard
      :query-form="queryForm"
      :selected-alerts="selectedAlerts"
      :loading="loading"
      :alert-list="alertList"
      :pagination="pagination"
      :has-active-filters="hasActiveFilters"
      @mark-all-read="markAllRead"
      @batch-delete="batchDelete"
      @clean-expired="cleanExpired"
      @load-alerts="loadAlerts"
      @query="handleQuery"
      @reset-query="resetQuery"
      @size-change="handleSizeChange"
      @page-change="handlePageChange"
      @selection-change="handleSelectionChange"
      @mark-read="markAsRead"
      @view-detail="viewDetail"
      @view-why="handleViewWhy"
      @start-chat="handleStartChat"
      @view-chart="handleViewChart"
      @resolve="handleResolve"
      @delete="handleDelete"
    />

    <AlertsDetailDialog v-model="detailDialogVisible" :alert="currentAlert" />

    <WhyDrawer v-model="whyDrawerVisible" :alert-record="currentWhyAlert" />

    <ChatPanel
      v-model="chatPanelVisible"
      :preseeded-symbol="currentChatSymbol"
      :preseeded-message="currentChatMessage"
    />
  </PageShell>
</template>

<script setup>
import { ref, reactive, computed, onMounted, onBeforeUnmount } from 'vue'
import {
  getAlerts,
  markAlertAsRead,
  resolveAlert,
  batchMarkAsRead,
  deleteAlert,
  batchDeleteAlerts,
  deleteExpiredAlerts,
  getAlertNotificationOverview,
  markAlertNotificationRead,
  retryFailedAlertNotifications
} from '@/api/alert'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ChatDotRound } from '@element-plus/icons-vue'
import { useRouter } from 'vue-router'
import { useAppStore } from '@/stores'
import { onWebSocketEvent, offWebSocketEvent } from '@/utils/websocket'
import { devError, devWarn } from '@/utils/devLog'
import { PageShell } from '@/components/layout'
import AlertNotificationRoutingPanel from '@/components/AlertNotificationRoutingPanel.vue'
import AlertsDetailDialog from './components/AlertsDetailDialog.vue'
import AlertsManagementCard from './components/AlertsManagementCard.vue'
import AlertsStatsBar from './components/AlertsStatsBar.vue'
// Cognitive Co-pilot 组件迁出至 @/features/copilot（与 § 9 模块边界一致）
import { WhyDrawer, ChatPanel } from '@/features/copilot'

const appStore = useAppStore()
const router = useRouter()
const wsConnected = computed(() => appStore.wsConnected)
const wsReconnecting = computed(() => appStore.wsReconnecting)

const queryForm = reactive({
  symbol: '',
  alertType: '',
  severity: '',
  isRead: '',
  lifecycleStatus: ''
})

const alertList = ref([])
const selectedAlerts = ref([])
const loading = ref(false)

const pagination = reactive({
  page: 1,
  size: 20,
  total: 0
})

const unreadCount = ref(0)
const todayAlerts = ref(0)
const severityCounts = reactive({
  CRITICAL: 0,
  HIGH: 0,
  MEDIUM: 0,
  LOW: 0
})
const lifecycleCounts = reactive({
  OPEN: 0,
  ACKED: 0,
  RESOLVED: 0
})
const suppressedCount = ref(0)
const notificationOverview = ref({
  subscriptions: [],
  channels: [],
  summary: {},
  deliveries: []
})

const detailDialogVisible = ref(false)
const currentAlert = ref(null)

const whyDrawerVisible = ref(false)
const currentWhyAlert = ref(null)

const chatPanelVisible = ref(false)
const currentChatSymbol = ref('BTCUSDT')
const currentChatMessage = ref('')

const handleViewWhy = (alert) => {
  currentWhyAlert.value = alert
  whyDrawerVisible.value = true
}

const handleOpenChat = () => {
  currentChatSymbol.value = 'BTCUSDT'
  currentChatMessage.value = ''
  chatPanelVisible.value = true
}

const handleStartChat = (alert) => {
  currentChatSymbol.value = alert.symbol || 'BTCUSDT'
  currentChatMessage.value = `我想对预警 [${alert.ruleName || alert.alertType || '未命名预警'}] (${alert.symbol}) 进行深入的诊断。触发时的当前价格是 ${alert.currentPrice || '未知'}，指标异常涨跌幅是 ${alert.changePercent || '未知'}%。请帮我查询相关指标并提出应对策略。`
  chatPanelVisible.value = true
}

// [P1-6] 跳转到行情中心、定位告警触发时刻的 K 线
const handleViewChart = (alert) => {
  if (!alert?.symbol) {
    ElMessage.warning('该预警缺少交易对，无法定位 K 线')
    return
  }
  const query = { symbol: alert.symbol }
  const at = alert.triggerTime
  if (at) {
    // 统一传毫秒时间戳，Market 视图据此定位/高亮
    const ts = typeof at === 'number' ? at : new Date(at).getTime()
    if (!Number.isNaN(ts)) {
      query.at = String(ts)
    }
  }
  if (alert.alertId) {
    query.alertId = alert.alertId
  }
  router.push({ name: 'Market', query })
}

const hasActiveFilters = computed(() => {
  return (
    queryForm.symbol ||
    queryForm.alertType ||
    queryForm.severity ||
    queryForm.isRead !== '' ||
    queryForm.lifecycleStatus
  )
})

const loadAlerts = async () => {
  loading.value = true
  try {
    const params = {
      current: pagination.page,
      size: pagination.size,
      ...queryForm,
      orderBy: 'trigger_time',
      orderDirection: 'desc'
    }

    Object.keys(params).forEach((key) => {
      if (params[key] === '' || params[key] === null || params[key] === undefined) {
        delete params[key]
      }
    })

    const res = await getAlerts(params)
    if (res) {
      alertList.value = res.records || res?.data?.records || []
      pagination.total = res.total || res?.data?.total || 0
      updateStats(alertList.value)
    }
  } catch (error) {
    devError('加载预警失败:', error)
    ElMessage.error('加载预警数据失败')
  } finally {
    loading.value = false
  }
}

const updateStats = (alerts) => {
  unreadCount.value = alerts.filter((a) => !a.isRead).length

  const today = new Date().setHours(0, 0, 0, 0)
  todayAlerts.value = alerts.filter((a) => {
    const alertDate = new Date(a.triggerTime).setHours(0, 0, 0, 0)
    return alertDate === today
  }).length

  severityCounts.CRITICAL = alerts.filter((a) => a.severity === 'CRITICAL').length
  severityCounts.HIGH = alerts.filter((a) => a.severity === 'HIGH').length
  severityCounts.MEDIUM = alerts.filter((a) => a.severity === 'MEDIUM').length
  severityCounts.LOW = alerts.filter((a) => a.severity === 'LOW').length

  lifecycleCounts.OPEN = alerts.filter((a) => (a.lifecycleStatus || 'OPEN') === 'OPEN').length
  lifecycleCounts.ACKED = alerts.filter((a) => a.lifecycleStatus === 'ACKED').length
  lifecycleCounts.RESOLVED = alerts.filter((a) => a.lifecycleStatus === 'RESOLVED').length
  suppressedCount.value = alerts.reduce(
    (sum, item) => sum + Math.max((item.dedupCount || 1) - 1, 0),
    0
  )
}

const loadNotificationOverview = async () => {
  try {
    const res = await getAlertNotificationOverview(20)
    notificationOverview.value = res?.data ||
      res || {
        subscriptions: [],
        channels: [],
        summary: {},
        deliveries: []
      }
  } catch (error) {
    devWarn('加载通知路由概览失败:', error)
  }
}

const handleQuery = () => {
  pagination.page = 1
  loadAlerts()
}

const resetQuery = () => {
  queryForm.symbol = ''
  queryForm.alertType = ''
  queryForm.severity = ''
  queryForm.isRead = ''
  queryForm.lifecycleStatus = ''
  handleQuery()
}

const handleSizeChange = (size) => {
  pagination.size = size
  loadAlerts()
}

const handlePageChange = (page) => {
  pagination.page = page
  loadAlerts()
}

const handleSelectionChange = (selection) => {
  selectedAlerts.value = selection
}

const markAsRead = async (id) => {
  try {
    await markAlertAsRead(id)
    ElMessage.success('标记成功')
    loadAlerts()
  } catch (error) {
    devError('标记失败:', error)
    ElMessage.error('标记失败')
  }
}

const markNotificationRead = async (id) => {
  try {
    await markAlertNotificationRead(id)
    ElMessage.success('通知已读')
    loadNotificationOverview()
  } catch (error) {
    devError('通知已读失败:', error)
    ElMessage.error('通知已读失败')
  }
}

const retryNotificationFailures = async () => {
  try {
    const res = await retryFailedAlertNotifications(20)
    const result = res?.data || res || {}
    ElMessage.success(`已重试 ${result.scanned || 0} 条，成功 ${result.delivered || 0} 条`)
    loadNotificationOverview()
  } catch (error) {
    devError('通知重试失败:', error)
    ElMessage.error('通知重试失败')
  }
}

const handleResolve = async (id) => {
  try {
    await resolveAlert(id)
    ElMessage.success('预警已解除')
    loadAlerts()
  } catch (error) {
    devError('解除失败:', error)
    ElMessage.error('解除预警失败')
  }
}

const markAllRead = async () => {
  if (selectedAlerts.value.length === 0) return

  try {
    const ids = selectedAlerts.value.map((a) => a.id)
    await batchMarkAsRead(ids)
    ElMessage.success(`成功标记 ${ids.length} 条预警为已读`)
    loadAlerts()
  } catch (error) {
    devError('批量标记失败:', error)
    ElMessage.error('批量标记失败')
  }
}

const viewDetail = (alert) => {
  currentAlert.value = alert
  detailDialogVisible.value = true
}

const mergeAlertBrief = (brief) => {
  if (!brief?.alertId) return
  const mergeOne = (alert) => {
    if (!alert) return alert
    const matched =
      alert.alertId === brief.alertId || String(alert.id || '') === String(brief.alertId)
    if (!matched) return alert
    return {
      ...alert,
      metadata: {
        ...(alert.metadata || {}),
        brief
      }
    }
  }
  alertList.value = alertList.value.map(mergeOne)
  if (currentAlert.value) {
    currentAlert.value = mergeOne(currentAlert.value)
  }
  if (currentWhyAlert.value) {
    currentWhyAlert.value = mergeOne(currentWhyAlert.value)
  }
}

const handleDelete = async (id) => {
  try {
    await ElMessageBox.confirm('确定要删除这条预警吗？', '删除确认', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      type: 'warning'
    })

    await deleteAlert(id)
    ElMessage.success('删除成功')
    loadAlerts()
  } catch (error) {
    if (error !== 'cancel') {
      devError('删除失败:', error)
      ElMessage.error('删除失败')
    }
  }
}

const batchDelete = async () => {
  if (selectedAlerts.value.length === 0) return

  try {
    await ElMessageBox.confirm(
      `确定要删除选中的 ${selectedAlerts.value.length} 条预警吗？`,
      '批量删除确认',
      {
        confirmButtonText: '确定',
        cancelButtonText: '取消',
        type: 'warning'
      }
    )

    const ids = selectedAlerts.value.map((a) => a.id)
    await batchDeleteAlerts(ids)
    ElMessage.success(`成功删除 ${ids.length} 条预警`)
    loadAlerts()
  } catch (error) {
    if (error !== 'cancel') {
      devError('批量删除失败:', error)
      ElMessage.error('批量删除失败')
    }
  }
}

const cleanExpired = async () => {
  try {
    await ElMessageBox.confirm('确定要清理30天前的已读预警吗？', '清理确认', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      type: 'warning'
    })

    const res = await deleteExpiredAlerts(30)
    ElMessage.success(`成功清理 ${res.deletedCount || 0} 条过期预警`)
    loadAlerts()
  } catch (error) {
    if (error !== 'cancel') {
      devError('清理失败:', error)
      ElMessage.error('清理过期预警失败')
    }
  }
}

onMounted(() => {
  loadAlerts()
  loadNotificationOverview()
  onWebSocketEvent('alertBrief', mergeAlertBrief)
})

onBeforeUnmount(() => {
  offWebSocketEvent('alertBrief', mergeAlertBrief)
})
</script>

<style scoped>
/* PageShell 已统一处理 padding / 背景 / 间距 */
.alerts-copilot-action {
  margin-top: 34px;
  background: var(--color-cognition) !important;
  border-color: var(--color-cognition) !important;
  color: var(--color-text-inverse) !important;
  font-weight: var(--font-weight-semibold) !important;
  box-shadow: 0 4px 10px rgba(139, 92, 246, 0.26) !important;
}

.alerts-copilot-action:hover,
.alerts-copilot-action:focus {
  background: #7c3aed !important;
  border-color: #7c3aed !important;
  box-shadow: 0 6px 14px rgba(139, 92, 246, 0.34) !important;
}

@media (max-width: 768px) {
  .alerts-copilot-action {
    margin-top: 0;
  }
}
</style>
