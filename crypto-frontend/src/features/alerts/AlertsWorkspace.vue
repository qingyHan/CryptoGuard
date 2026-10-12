<template>
  <PageShell
    :data-state="alertDataState.state"
    :aria-busy="alertDataState.state === DATA_STATES.LOADING"
  >
    <template #actions>
      <CopilotLaunchButton
        :context="{
          kind: 'GENERAL',
          symbol: submittedQuery.symbol || 'BTC-USDT',
          sourceRoute: '/alerts',
          label: '来自预警管理'
        }"
      />
    </template>

    <template #meta>
      <AlertsStatsBar
        v-if="!loading && !loadError"
        :ws-connected="wsConnected"
        :ws-reconnecting="wsReconnecting"
        :fallback-available="!loadError"
        :pagination="pagination"
        :page-count="alertList.length"
        :unread-count="unreadCount"
        :today-alerts="todayAlerts"
        :lifecycle-counts="lifecycleCounts"
        :suppressed-count="suppressedCount"
        :severity-counts="severityCounts"
      />
    </template>

    <AlertNotificationRoutingPanel
      :data="notificationOverview"
      :data-state="notificationDataState"
      @reload="loadNotificationOverview"
      @read="markNotificationRead"
      @retry="retryNotificationFailures"
    />

    <AlertsManagementCard
      :query-form="queryForm"
      :submitted-query="submittedQuery"
      :has-pending-filters="hasPendingFilters"
      :selected-alerts="selectedAlerts"
      :loading="loading"
      :load-error="loadError"
      :data-state="alertDataState"
      :alert-list="alertList"
      :pagination="pagination"
      :has-active-filters="hasActiveFilters"
      @mark-all-read="markAllRead"
      @batch-delete="batchDelete"
      @clean-expired="cleanExpired"
      @load-alerts="loadAlerts"
      @query="handleQuery"
      @clear-filter="clearSubmittedFilter"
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

    <WhyDrawer
      v-model="whyDrawerVisible"
      :alert-record="currentWhyAlert"
      @focus-market-event="handleWhyDrilldown"
      @continue-chat="handleContinueFromWhy"
    />
  </PageShell>
</template>

<script setup>
import { ref, reactive, computed, onMounted, onBeforeUnmount } from 'vue'
import { parseDateTime } from '@/utils/datetime'
import {
  unwrapNotificationResponse,
  isNotificationPermissionError
} from '@/utils/notificationResponse'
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
import { useRouter } from 'vue-router'
import { useAppStore } from '@/stores'
import { onWebSocketEvent, offWebSocketEvent } from '@/utils/websocket'
import { devError, devWarn } from '@/utils/devLog'
import { PageShell } from '@/components/layout'
import AlertNotificationRoutingPanel from '@/features/alerts/components/AlertNotificationRoutingPanel.vue'
import AlertsDetailDialog from './components/AlertsDetailDialog.vue'
import AlertsManagementCard from './components/AlertsManagementCard.vue'
import AlertsStatsBar from './components/AlertsStatsBar.vue'
import { WhyDrawer } from '@/features/copilot'
import CopilotLaunchButton from '@/features/copilot/components/CopilotLaunchButton.vue'
import { COPILOT_CONTEXT_KIND, copilotContextToQuery } from '@/features/copilot/copilotContext'
import { useCopilotLaunchStore } from '@/features/copilot/stores/copilotLaunch'
import { DATA_STATES, createDataState } from '@/utils/dataState'

const appStore = useAppStore()
const router = useRouter()
const copilotLaunchStore = useCopilotLaunchStore()
const wsConnected = computed(() => appStore.wsConnected)
const wsReconnecting = computed(() => appStore.wsReconnecting)

const queryForm = reactive({
  symbol: '',
  alertType: '',
  severity: '',
  isRead: '',
  lifecycleStatus: ''
})
// 表单是草稿；刷新、翻页和操作后的重载仅使用已提交条件。
const submittedQuery = reactive({ ...queryForm })
const hasPendingFilters = computed(() =>
  Object.keys(submittedQuery).some((key) => queryForm[key] !== submittedQuery[key])
)

const alertList = ref([])
const selectedAlerts = ref([])
const loading = ref(false)
const loadError = ref('')
let alertRequestId = 0
const alertDataState = computed(() =>
  createDataState({
    state: loading.value
      ? DATA_STATES.LOADING
      : loadError.value
        ? DATA_STATES.ERROR
        : alertList.value.length
          ? DATA_STATES.SUCCESS
          : DATA_STATES.EMPTY,
    data: alertList.value,
    retryable: Boolean(loadError.value)
  })
)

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
const notificationLoadError = ref('')
const notificationPermissionDenied = ref(false)
const notificationLoading = ref(false)
const notificationHasSnapshot = ref(false)
let notificationRequestId = 0
const notificationDataState = computed(() =>
  createDataState({
    state: notificationPermissionDenied.value
      ? DATA_STATES.PERMISSION_DENIED
      : notificationLoading.value
        ? DATA_STATES.LOADING
        : notificationLoadError.value
          ? notificationHasSnapshot.value
            ? DATA_STATES.DEGRADED
            : DATA_STATES.ERROR
          : DATA_STATES.SUCCESS,
    data: notificationPermissionDenied.value ? null : notificationOverview.value,
    errorCode: notificationLoadError.value ? 'alert_notification_overview_unavailable' : null,
    retryable: !notificationPermissionDenied.value && Boolean(notificationLoadError.value)
  })
)

const detailDialogVisible = ref(false)
const currentAlert = ref(null)

const whyDrawerVisible = ref(false)
const currentWhyAlert = ref(null)

const handleViewWhy = (alert) => {
  currentWhyAlert.value = alert
  whyDrawerVisible.value = true
}

const openCopilot = (context) => {
  const preparedContext = copilotLaunchStore.prepare(context)
  return router.push({
    name: 'Copilot',
    query: copilotContextToQuery(preparedContext)
  })
}

const handleStartChat = (alert) => {
  return openCopilot({
    kind: COPILOT_CONTEXT_KIND.ALERT,
    symbol: alert.symbol || 'BTC-USDT',
    alertId: alert.alertId || alert.id || '',
    timestamp: alert.triggerTime,
    sourceRoute: '/alerts',
    label: `来自预警列表 · ${alert.symbol || '未知交易对'}`,
    initialMessage: `我想对预警 [${alert.ruleName || alert.alertType || '未命名预警'}] (${alert.symbol || '未知交易对'}) 进行深入诊断。触发价格是 ${alert.currentPrice || '未知'}，异常涨跌幅是 ${alert.changePercent || '未知'}%。请先查询项目内证据，再给出只读判断和后续验证建议。`
  })
}

const handleContinueFromWhy = (context) => {
  whyDrawerVisible.value = false
  return openCopilot({
    kind: COPILOT_CONTEXT_KIND.ALERT,
    symbol: context.symbol || 'BTC-USDT',
    alertId: context.alertId || '',
    evidenceNodeIds: Array.isArray(context.evidenceNodeIds) ? context.evidenceNodeIds : [],
    sourceRoute: '/alerts',
    label: context.contextLabel || '来自智能追因',
    initialMessage: context.message || ''
  })
}

const handleWhyDrilldown = (context) => {
  if (!context?.symbol) {
    ElMessage.warning('该证据缺少交易对，无法定位行情')
    return
  }

  const query = { symbol: context.symbol }
  const timestamp = parseDateTime(context.timestamp)?.getTime()
  if (timestamp === undefined) {
    ElMessage.warning('该证据缺少有效的业务时间，无法定位行情')
    return
  }
  query.at = String(timestamp)
  if (context.alertId) query.alertId = String(context.alertId)
  if (context.nodeId) query.evidenceNodeId = context.nodeId
  if (context.nodeType) query.evidenceNodeType = context.nodeType
  router.push({ name: 'Market', query })
}

// 跳转到行情中心、定位告警触发时刻的 K 线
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
  return Boolean(
    submittedQuery.symbol ||
    submittedQuery.alertType ||
    submittedQuery.severity ||
    submittedQuery.isRead !== '' ||
    submittedQuery.lifecycleStatus
  )
})

const loadAlerts = async () => {
  const requestId = ++alertRequestId
  loading.value = true
  loadError.value = ''
  // 请求边界清除上一页数据和选择，失败时也不能把旧结果归到新条件下。
  alertList.value = []
  selectedAlerts.value = []
  pagination.total = 0
  updateStats([])
  try {
    const params = {
      current: pagination.page,
      size: pagination.size,
      ...submittedQuery,
      orderBy: 'trigger_time',
      orderDirection: 'desc'
    }

    Object.keys(params).forEach((key) => {
      if (params[key] === '' || params[key] === null || params[key] === undefined) {
        delete params[key]
      }
    })

    const res = await getAlerts(params)
    if (requestId !== alertRequestId) return
    const payload = res?.data ?? res
    const total = Number(payload?.total)
    if (
      !payload ||
      typeof payload !== 'object' ||
      !Array.isArray(payload.records) ||
      !Number.isSafeInteger(total) ||
      total < 0
    ) {
      throw new Error('预警分页响应格式无效')
    }
    alertList.value = payload.records
    pagination.total = total
    updateStats(alertList.value)
  } catch (error) {
    if (requestId !== alertRequestId) return
    devError('加载预警失败:', error)
    if (isNotificationPermissionError(error)) {
      alertList.value = []
      selectedAlerts.value = []
      pagination.total = 0
      updateStats([])
      currentAlert.value = null
      currentWhyAlert.value = null
      detailDialogVisible.value = false
      whyDrawerVisible.value = false
    }
    loadError.value = error?.message || '预警数据加载失败，请检查服务状态后重试'
    ElMessage.error('加载预警数据失败')
  } finally {
    if (requestId === alertRequestId) loading.value = false
  }
}

const updateStats = (alerts) => {
  unreadCount.value = alerts.filter((a) => !a.isRead).length

  const today = new Date().setHours(0, 0, 0, 0)
  todayAlerts.value = alerts.filter((a) => {
    const alertDate = parseDateTime(a.triggerTime)?.setHours(0, 0, 0, 0)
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

const revokeNotificationAccess = (error) => {
  if (!isNotificationPermissionError(error)) return
  // Invalidate in-flight reads so an older success cannot restore revoked data.
  notificationRequestId++
  notificationLoading.value = false
  notificationPermissionDenied.value = true
  notificationHasSnapshot.value = false
  notificationOverview.value = { subscriptions: [], channels: [], summary: {}, deliveries: [] }
}

const loadNotificationOverview = async () => {
  const requestId = ++notificationRequestId
  notificationLoading.value = true
  notificationLoadError.value = ''
  try {
    const res = await getAlertNotificationOverview(20)
    if (requestId !== notificationRequestId) return
    const snapshot = unwrapNotificationResponse(res)
    if (
      !snapshot ||
      typeof snapshot !== 'object' ||
      Array.isArray(snapshot) ||
      !snapshot.summary ||
      typeof snapshot.summary !== 'object' ||
      Array.isArray(snapshot.summary)
    ) {
      throw new Error('通知路由概览响应格式无效')
    }
    notificationOverview.value = snapshot
    notificationHasSnapshot.value = true
    notificationPermissionDenied.value = false
  } catch (error) {
    if (requestId !== notificationRequestId) return
    revokeNotificationAccess(error)
    notificationLoadError.value = error?.message || '通知路由概览加载失败'
    devWarn('加载通知路由概览失败:', error)
  } finally {
    if (requestId === notificationRequestId) notificationLoading.value = false
  }
}

const handleQuery = () => {
  Object.assign(submittedQuery, queryForm)
  pagination.page = 1
  return loadAlerts()
}

const clearSubmittedFilter = (field) => {
  if (!Object.hasOwn(submittedQuery, field)) return
  submittedQuery[field] = ''
  queryForm[field] = ''
  pagination.page = 1
  return loadAlerts()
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
  pagination.page = 1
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
    const result = unwrapNotificationResponse(await markAlertNotificationRead(id))
    if (result !== null) throw new Error('通知已读结果无效')
    ElMessage.success('通知已读')
    loadNotificationOverview()
  } catch (error) {
    devError('通知已读失败:', error)
    revokeNotificationAccess(error)
    ElMessage.error('通知已读失败')
  }
}

const retryNotificationFailures = async () => {
  try {
    const res = await retryFailedAlertNotifications(20)
    const result = unwrapNotificationResponse(res)
    if (
      !result ||
      typeof result !== 'object' ||
      !Number.isInteger(result.scanned) ||
      result.scanned < 0 ||
      !Number.isInteger(result.delivered) ||
      result.delivered < 0 ||
      result.delivered > result.scanned
    ) {
      throw new Error('通知重试结果无效')
    }
    ElMessage.success(`已重试 ${result.scanned || 0} 条，成功 ${result.delivered || 0} 条`)
    loadNotificationOverview()
  } catch (error) {
    devError('通知重试失败:', error)
    revokeNotificationAccess(error)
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

const reportBatchOutcome = (response, requested, action) => {
  const result = response?.data ?? response
  if (
    !Number.isInteger(result?.success) ||
    result.success < 0 ||
    result.success > requested ||
    result.total !== requested
  )
    throw new Error('批量预警操作结果无效')
  const message = `${action} ${result.success}/${requested} 条预警`
  if (result.success === requested) ElMessage.success(message)
  else ElMessage.warning(`${message}，部分记录未处理，请刷新确认`)
}

const markAllRead = async () => {
  if (selectedAlerts.value.length === 0) return

  try {
    const ids = selectedAlerts.value.map((a) => a.id)
    reportBatchOutcome(await batchMarkAsRead(ids), ids.length, '标记已读')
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
    reportBatchOutcome(await batchDeleteAlerts(ids), ids.length, '删除')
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
    const result = res?.data ?? res
    if (!Number.isInteger(result?.deleted) || result.deleted < 0) {
      throw new Error('清理预警结果无效')
    }
    ElMessage.success(`成功清理 ${result.deleted} 条过期预警`)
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
  alertRequestId++
  notificationRequestId++
  offWebSocketEvent('alertBrief', mergeAlertBrief)
})
</script>
