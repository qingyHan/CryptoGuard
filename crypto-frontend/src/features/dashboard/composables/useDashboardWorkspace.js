import { ref, reactive, onMounted, onUnmounted, computed, watch } from 'vue'
import { useAppStore, useMarketStore } from '@/stores'
import { getMarketList, getMarketKline } from '@/api/market'
import { getDq, getDqTrend, getReleaseGate, getSourceHealth, getSourceTrend } from '@/api/monitor'
import { getAlerts } from '@/api/alert'
import { formatDateTime, formatMonthDayTime, formatTimeOnly, parseDateTime } from '@/utils/datetime'
import { normalizeSymbol as normalizeSymbolUtil } from '@/utils/formatters'
import { resolveDashboardRefreshPlan } from '@/utils/dashboardRefreshPolicy'
import { devError, devWarn } from '@/utils/devLog'
import { readChartTokens } from '@/assets/styles/chartTheme'
import { useTheme } from '@/composables/useTheme'
import {
  getConnectionStatus,
  subscribeToPriceUpdate,
  unsubscribeFromPriceUpdate
} from '@/utils/websocket'

export function useDashboardWorkspace() {
  const appStore = useAppStore()
  const marketStore = useMarketStore()
  const { resolvedTheme } = useTheme()
  const dashboardChartColors = computed(() => readChartTokens(resolvedTheme.value))

  // 加载状态
  const initialLoading = ref(true)
  const loadError = ref('')
  const loadWarning = ref('')

  // 核心数据
  const coreData = reactive({
    btcPrice: 0,
    btcChange: 0,
    btcVolume: 0,
    ethPrice: 0,
    ethChange: 0,
    ethVolume: 0,
    activeAlerts: 0,
    newAlerts: 0,
    criticalAlerts: 0,
    highAlerts: 0,
    latestAlertTime: new Date(),
    dataLatency: 0
  })

  // 数据流统计
  const dataFlow = reactive({
    throughput: 0,
    totalProcessed: 0,
    okxReceived: 0,
    kafkaBuffered: 0,
    flinkProcessed: 0,
    clickhouseStored: 0,
    alertsGenerated: 0
  })

  // 数据质量指标
  const dqStats = reactive({
    avgScore: 0,
    missingRate: 0,
    outlierRate: 0,
    coverage: 0
  })
  const dqTrend = ref([])
  const sourceTrend = ref([])

  const sourceHealth = reactive({
    globalCoverage: 0,
    degradedSymbols: 0,
    healthySymbols: 0,
    activeSymbols: 0,
    expectedSources: 3,
    status: 'STARTING'
  })
  const dqIncident = reactive({
    status: 'STARTING',
    statusReason: 'not-evaluated-yet',
    source: '',
    sourceLabel: ''
  })

  // 当前日期时间
  const currentDateTime = ref('')
  const updateDateTime = () => {
    currentDateTime.value = formatMonthDayTime(new Date(), { showSeconds: true })
  }

  const activeFlinkStates = new Set([
    'RUNNING',
    'RESTARTING',
    'CREATED',
    'INITIALIZING',
    'DEPLOYING',
    'RECONCILING',
    'CANCELLING',
    'FAILING'
  ])

  const pickPreferredFlinkJob = (jobs) => {
    if (!Array.isArray(jobs) || jobs.length === 0) {
      return null
    }
    return (
      jobs.find((job) => String(job?.status || '').toUpperCase() === 'RUNNING') ||
      jobs.find((job) => activeFlinkStates.has(String(job?.status || '').toUpperCase())) ||
      jobs[0]
    )
  }

  // 服务状态 — synced to Pinia
  const serviceStatus = computed(() => appStore.serviceStatus)

  const systemStatusType = computed(() => {
    const s = serviceStatus.value
    const statuses = [s.kafka, s.flink, s.api]
    if (statuses.every((v) => v === 'healthy')) return 'success'
    if (statuses.some((v) => v === 'error')) return 'danger'
    return 'warning'
  })

  const systemStatusText = computed(() => {
    if (systemStatusType.value === 'success') return '正常运行'
    if (systemStatusType.value === 'danger') return '服务异常'
    return '部分降级'
  })

  const wsConnected = computed(() => appStore.wsConnected)
  const realtimeSubscriptionCount = ref(0)
  const priceSubscriptions = new Set()
  const coreRealtimeSymbols = ['BTC-USDT', 'ETH-USDT']

  // 图表数据（与Pinia联动）
  const selectedSymbol = computed({
    get: () => marketStore.selectedSymbol,
    set: (val) => marketStore.setSelectedSymbol(val)
  })
  const priceInterval = ref('1m') // 默认1分钟，短时间也能显示数据
  // Use Pinia store as single source of truth for alerts
  const latestAlerts = computed(() => appStore.latestAlerts)
  const unreadAlertCount = computed(() => appStore.unreadAlertCount)
  const klineData = ref([])
  const dashboardRefreshPlan = computed(() =>
    resolveDashboardRefreshPlan({
      websocketConnected: wsConnected.value,
      priceSubscriptionsCount: realtimeSubscriptionCount.value
    })
  )

  // 格式化K线时间显示
  const formatKlineTime = (timestamp) => {
    const date = parseDateTime(timestamp)
    if (!date) return ''
    if (priceInterval.value === '1d') {
      return date.toLocaleDateString('zh-CN', { month: '2-digit', day: '2-digit' })
    } else if (priceInterval.value === '1h') {
      return formatMonthDayTime(date, { showSeconds: false })
    } else {
      return formatTimeOnly(date, { showSeconds: false })
    }
  }

  // 价格图表配置
  const priceChartOption = computed(() => ({
    tooltip: {
      trigger: 'axis',
      formatter: (params) => {
        const point = params[0]
        const timeStr = formatDateTime(klineData.value[point.dataIndex]?.timestamp, {
          showDate: true,
          showSeconds: false
        })
        return `${timeStr}<br/>价格: $${parseFloat(point.value).toLocaleString()}`
      }
    },
    xAxis: {
      type: 'category',
      data: klineData.value.map((k) => formatKlineTime(k.timestamp)),
      boundaryGap: false,
      axisLabel: {
        rotate: priceInterval.value === '1h' ? 30 : 0,
        fontSize: 11
      }
    },
    yAxis: {
      type: 'value',
      scale: true,
      axisLabel: {
        formatter: '${value}'
      }
    },
    series: [
      {
        name: '价格',
        type: 'line',
        data: klineData.value.map((k) => k.close),
        smooth: true,
        lineStyle: {
          width: 2,
          color: dashboardChartColors.value['color-brand-500']
        }
      }
    ],
    grid: {
      left: '3%',
      right: '4%',
      bottom: '3%',
      containLabel: true
    }
  }))

  // DQ趋势图表选项已移至 DataQualityPanel.vue

  // 加载市场数据（仅后端数据源）
  const loadMarketData = async () => {
    const startTime = Date.now()
    let sourceAvailable = false
    try {
      let dataList = []

      // 首先尝试从后端获取
      try {
        const res = await getMarketList()
        if (Array.isArray(res)) {
          dataList = res
        } else if (res && Array.isArray(res.data)) {
          dataList = res.data
        }
      } catch (e) {
        devWarn('后端市场数据获取失败:', e.message)
      }

      const hasValidPrice = dataList.some(
        (item) => parseFloat(item.price || item.lastPrice || 0) > 0
      )
      sourceAvailable = hasValidPrice
      if (!hasValidPrice) {
        devWarn('后端暂未返回有效市场价格')
      }

      const latency = Date.now() - startTime
      coreData.dataLatency = latency

      // 使用共享的 normalizeSymbol 工具函数
      if (dataList.length > 0) {
        dataList.forEach((item) => {
          const symbol = normalizeSymbolUtil(item.symbol)
          const price = parseFloat(item.price || item.lastPrice || 0)
          const change = parseFloat(item.change24h || item.changePercent24h || 0)
          const volume = parseFloat(item.volume24h || item.volume || 0)

          if (symbol === 'BTC-USDT') {
            coreData.btcPrice = price > 0 ? price : coreData.btcPrice
            coreData.btcChange = change !== 0 ? change : coreData.btcChange
            coreData.btcVolume = volume > 0 ? volume : coreData.btcVolume
          } else if (symbol === 'ETH-USDT') {
            coreData.ethPrice = price > 0 ? price : coreData.ethPrice
            coreData.ethChange = change !== 0 ? change : coreData.ethChange
            coreData.ethVolume = volume > 0 ? volume : coreData.ethVolume
          }
        })
        appStore.updateServiceStatus('api', latency < 2000 ? 'healthy' : 'warning')
      } else {
        devWarn('市场数据为空')
        appStore.updateServiceStatus('api', 'warning')
      }
    } catch (error) {
      devError('加载市场数据失败:', error)
      appStore.updateServiceStatus('api', 'error')
      coreData.dataLatency = 0
    }
    return sourceAvailable
  }

  const applyRealtimeCorePrice = (payload) => {
    const symbol = normalizeSymbolUtil(payload?.symbol)
    const price = Number(payload?.price ?? payload?.lastPrice ?? 0)
    const change24h = Number(payload?.change24h ?? payload?.changePercent ?? 0)

    if (!symbol || !(price > 0)) {
      return
    }

    if (symbol === 'BTC-USDT') {
      coreData.btcPrice = price
      if (Number.isFinite(change24h)) {
        coreData.btcChange = change24h
      }
    } else if (symbol === 'ETH-USDT') {
      coreData.ethPrice = price
      if (Number.isFinite(change24h)) {
        coreData.ethChange = change24h
      }
    } else {
      return
    }

    coreData.dataLatency = 0
    appStore.updateServiceStatus('api', 'healthy')
  }

  const syncCoreRealtimeSubscriptions = () => {
    if (!wsConnected.value && !getConnectionStatus()) {
      Array.from(priceSubscriptions).forEach((symbol) => {
        unsubscribeFromPriceUpdate(symbol)
      })
      priceSubscriptions.clear()
      realtimeSubscriptionCount.value = 0
      return
    }

    coreRealtimeSymbols.forEach((symbol) => {
      if (!priceSubscriptions.has(symbol)) {
        const sub = subscribeToPriceUpdate(symbol, applyRealtimeCorePrice)
        if (sub) {
          priceSubscriptions.add(symbol)
        }
      }
    })

    realtimeSubscriptionCount.value = priceSubscriptions.size
  }

  // 改变价格走势时间周期
  const changePriceInterval = (interval) => {
    priceInterval.value = interval
    loadKlineData()
  }

  const onSymbolsLoaded = (loadedSymbols) => {
    marketStore.symbols = loadedSymbols
    loadKlineData()
  }

  // 加载K线数据（仅后端数据源）
  const loadKlineData = async () => {
    let sourceAvailable = false
    try {
      let klineList = []

      // 首先尝试从后端获取
      try {
        const res = await getMarketKline(selectedSymbol.value, priceInterval.value, 'fused', 100)
        if (res) {
          if (Array.isArray(res)) {
            klineList = res
          } else if (res.data) {
            if (Array.isArray(res.data)) {
              klineList = res.data
            } else if (res.data.data && Array.isArray(res.data.data)) {
              klineList = res.data.data
            }
          } else if (res.records && Array.isArray(res.records)) {
            klineList = res.records
          }
        }
      } catch (e) {
        devWarn('后端K线数据获取失败:', e.message)
      }

      if (klineList.length === 0) {
        devWarn(`${selectedSymbol.value} 后端暂无K线数据`)
      }

      if (klineList.length > 0) {
        // 转换数据格式并按时间排序
        klineData.value = klineList
          .filter((item) => item && (item.openTime || item.timestamp))
          .map((item) => ({
            timestamp: item.openTime || item.timestamp,
            open: parseFloat(item.open || item.openPrice || 0),
            high: parseFloat(item.high || item.highPrice || 0),
            low: parseFloat(item.low || item.lowPrice || 0),
            close: parseFloat(item.close || item.closePrice || item.price || 0),
            volume: parseFloat(item.volume || item.vol || 0)
          }))
          .filter((item) => item.close > 0)
          .sort((a, b) => {
            const ta = parseDateTime(a.timestamp)?.getTime() || 0
            const tb = parseDateTime(b.timestamp)?.getTime() || 0
            return ta - tb
          })
        sourceAvailable = klineData.value.length > 0
      } else {
        devWarn(`${selectedSymbol.value} 暂无K线数据`)
        if (klineData.value.length === 0) {
          klineData.value = []
        }
      }
    } catch (error) {
      devError('加载K线数据失败:', error)
      if (klineData.value.length === 0) {
        klineData.value = []
      }
    }
    return sourceAvailable
  }

  // 加载预警数据
  const loadAlerts = async () => {
    try {
      const res = await getAlerts({
        current: 1,
        size: 10,
        orderBy: 'trigger_time',
        orderDirection: 'desc'
      })
      const sourceAvailable = res != null

      // 处理不同的响应格式
      let records = []
      let total = 0

      if (res) {
        if (Array.isArray(res)) {
          records = res
          total = res.length
        } else if (res.records) {
          records = res.records
          total = res.total || records.length
        } else if (res.data) {
          if (Array.isArray(res.data)) {
            records = res.data
            total = res.data.length
          } else if (res.data.records) {
            records = res.data.records
            total = res.data.total || records.length
          }
        }
      }

      if (records.length > 0) {
        // Sync alerts to Pinia store (single source of truth)
        records.slice(0, 10).forEach((a) => appStore.addAlert(a))
        const unread = records.filter((a) => !a.isRead && a.isRead !== 1).length
        appStore.setUnreadCount(unread)

        // 统计预警数量
        coreData.activeAlerts = total
        coreData.criticalAlerts = records.filter((a) => a.severity === 'CRITICAL').length
        coreData.highAlerts = records.filter((a) => a.severity === 'HIGH').length
        coreData.newAlerts = unread

        if (records[0] && records[0].triggerTime) {
          coreData.latestAlertTime = parseDateTime(records[0].triggerTime) || new Date()
        }
      } else {
        appStore.latestAlerts = []
        coreData.activeAlerts = 0
        coreData.criticalAlerts = 0
        coreData.highAlerts = 0
        coreData.newAlerts = 0
        appStore.setUnreadCount(0)
      }
      return sourceAvailable
    } catch (error) {
      devError('加载预警数据失败:', error)
      appStore.latestAlerts = []
      coreData.activeAlerts = 0
      coreData.criticalAlerts = 0
      coreData.highAlerts = 0
      coreData.newAlerts = 0
      appStore.setUnreadCount(0)
      return false
    }
  }

  // 更新数据流统计 - 从后端获取真实数据
  const updateDataFlowStats = async () => {
    let sourceAvailable = false
    try {
      const { getDataFlowOverview } = await import('@/api/monitor')
      const overview = await getDataFlowOverview()

      if (overview) {
        sourceAvailable = true
        // 更新Kafka数据 - Kafka接收的就是OKX的数据
        if (overview.kafka) {
          const kafkaData = overview.kafka
          const received = parseInt(kafkaData.messagesReceived) || 0
          const rps = parseFloat(kafkaData.messagesPerSecond) || 0
          const lag = parseInt(kafkaData.consumerLag) || parseInt(kafkaData.lag) || 0

          // OKX -> Kafka: 显示已接收的消息数
          dataFlow.okxReceived = received
          // Kafka队列: 显示消费者延迟
          dataFlow.kafkaBuffered = lag > 0 ? lag : received
          // 吞吐量
          dataFlow.throughput = rps

          const kafkaStatus = kafkaData.status || 'STARTING'
          appStore.updateServiceStatus(
            'kafka',
            kafkaStatus === 'RUNNING' || kafkaStatus === 'running' ? 'healthy' : 'warning'
          )
        } else {
          appStore.updateServiceStatus('kafka', 'warning')
        }

        // 更新Flink数据
        if (overview.flink) {
          const flinkData = overview.flink
          let flinkJob = null
          if (Array.isArray(flinkData)) {
            flinkJob = pickPreferredFlinkJob(flinkData)
          } else if (flinkData.jobs && Array.isArray(flinkData.jobs)) {
            flinkJob = pickPreferredFlinkJob(flinkData.jobs)
          } else {
            flinkJob = flinkData
          }

          if (flinkJob) {
            const processed =
              parseInt(flinkJob.recordsProcessed) || parseInt(flinkJob.totalProcessed) || 0

            dataFlow.flinkProcessed = processed
            dataFlow.totalProcessed = dataFlow.flinkProcessed

            const status = flinkJob.status || 'STARTING'
            appStore.updateServiceStatus(
              'flink',
              status === 'RUNNING' || status === 'running' ? 'healthy' : 'warning'
            )
          } else {
            appStore.updateServiceStatus('flink', 'warning')
          }
        } else {
          appStore.updateServiceStatus('flink', 'warning')
        }

        // 更新ClickHouse数据（仅真实值）
        if (overview.clickhouse) {
          const stored =
            parseInt(overview.clickhouse.recordsWritten) ||
            parseInt(overview.clickhouse.totalWrites) ||
            0
          dataFlow.clickhouseStored = stored
        } else {
          dataFlow.clickhouseStored = 0
        }
      } else {
        // API返回空数据，但不改变已有数据
        appStore.updateServiceStatus('kafka', 'warning')
        appStore.updateServiceStatus('flink', 'warning')
      }

      // 从预警数据获取告警统计
      try {
        const alertRes = await getAlerts({ current: 1, size: 10 })
        if (alertRes) {
          dataFlow.alertsGenerated =
            alertRes.total || (alertRes.records && alertRes.records.length) || 0
        }
      } catch (alertError) {
        devWarn('获取预警统计失败:', alertError)
      }

      // 获取DQ指标
      try {
        const dq = await getDq()
        if (dq) {
          dqStats.avgScore = Number(dq.avgScore || 0)
          dqStats.missingRate = Number(dq.missingRate || 0)
          dqStats.outlierRate = Number(dq.outlierRate || 0)
          dqStats.coverage =
            dq.coverage !== undefined ? Number(dq.coverage) : 1 - dqStats.missingRate
        }
      } catch (dqError) {
        devWarn('获取DQ指标失败:', dqError)
      }

      // 获取多源覆盖率健康指标
      try {
        const health = await getSourceHealth()
        if (health) {
          sourceHealth.globalCoverage = Number(health.globalCoverage || 0)
          sourceHealth.degradedSymbols = Number(health.degradedSymbols || 0)
          sourceHealth.healthySymbols = Number(health.healthySymbols || 0)
          sourceHealth.activeSymbols = Number(health.activeSymbols || 0)
          sourceHealth.expectedSources = Number(health.expectedSources || 3)
          sourceHealth.status = health.status || 'STARTING'

          if (sourceHealth.degradedSymbols > 0 && serviceStatus.value.kafka === 'healthy') {
            appStore.updateServiceStatus('kafka', 'warning')
          }
        }
      } catch (sourceError) {
        devWarn('获取多源健康指标失败:', sourceError)
      }

      try {
        const releaseGate = await getReleaseGate()
        const dqGate = releaseGate?.dqQuarantine
        if (!dqGate?.incidentStatus) {
          dqIncident.status = 'UNKNOWN'
          dqIncident.statusReason = 'releaseGateDqQuarantine=missing'
        } else {
          dqIncident.status = dqGate.incidentStatus
          dqIncident.statusReason =
            dqGate.incidentReason || (dqIncident.status === 'PASS' ? 'stable' : 'not-evaluated-yet')
        }
        dqIncident.source = 'release-gate'
        dqIncident.sourceLabel = '发布门禁'
      } catch (gateError) {
        dqIncident.status = 'UNKNOWN'
        dqIncident.statusReason = `releaseGate=unavailable,error=${gateError?.message || 'unknown'}`
        dqIncident.source = 'release-gate'
        dqIncident.sourceLabel = '发布门禁'
        devWarn('获取发布门禁DQ事件态失败:', gateError)
      }
    } catch (error) {
      devError('获取数据流统计失败:', error)
      // 数据获取失败时，设置警告状态，但不重置数据
      appStore.updateServiceStatus('kafka', 'warning')
      appStore.updateServiceStatus('flink', 'warning')
    }
    return sourceAvailable
  }

  const loadDqTrend = async () => {
    try {
      const res = await getDqTrend(60)
      const rows = Array.isArray(res) ? res : res?.data || []
      if (rows.length > 0) {
        const normalized = rows.map((row) => ({
          ts: row.ts || row.timestamp || row.time,
          avgScore: row.avg_score ?? row.avgScore ?? 0
        }))
        dqTrend.value = normalized.reverse()
      }
      return true
    } catch (error) {
      devWarn('获取DQ趋势失败:', error)
      return false
    }
  }

  const loadSourceTrend = async () => {
    try {
      const res = await getSourceTrend(60)
      const rows = Array.isArray(res) ? res : res?.data || []
      if (rows.length > 0) {
        const normalized = rows.map((row) => ({
          ts: row.ts || row.timestamp || row.time,
          global_coverage: row.global_coverage ?? row.globalCoverage ?? 0
        }))
        sourceTrend.value = normalized.reverse()
      }
      return true
    } catch (error) {
      devWarn('获取源覆盖率趋势失败:', error)
      return false
    }
  }

  const loadDashboardSources = async () => {
    const sourceLabels = ['市场价格', 'K 线', '预警', '数据流', 'DQ 趋势', '多源覆盖趋势']
    const results = await Promise.all([
      loadMarketData(),
      loadKlineData(),
      loadAlerts(),
      updateDataFlowStats(),
      loadDqTrend(),
      loadSourceTrend()
    ])
    const failures = sourceLabels.filter((_, index) => results[index] === false)

    if (failures.length === sourceLabels.length) {
      loadError.value = '仪表盘数据源均不可用，请检查核心服务后重试'
      loadWarning.value = ''
      return
    }

    loadError.value = ''
    loadWarning.value = failures.length
      ? `部分数据暂不可用：${failures.join('、')}。其余可用数据仍保留展示。`
      : ''
  }

  // 重新加载（错误恢复）
  const retryLoad = async () => {
    initialLoading.value = true
    loadError.value = ''
    loadWarning.value = ''
    try {
      await loadDashboardSources()
    } catch (e) {
      loadError.value = e.message || '数据加载失败'
    } finally {
      initialLoading.value = false
    }
  }

  // 生命周期
  let marketRefreshTimer = null
  let klineRefreshTimer = null
  let alertRefreshTimer = null
  let dataFlowTimer = null
  let dateTimeTimer = null
  let dqTimer = null

  const startDashboardRefreshTimers = () => {
    if (marketRefreshTimer) clearInterval(marketRefreshTimer)
    if (klineRefreshTimer) clearInterval(klineRefreshTimer)
    if (alertRefreshTimer) clearInterval(alertRefreshTimer)

    const plan = dashboardRefreshPlan.value
    marketRefreshTimer = setInterval(() => {
      loadMarketData()
    }, plan.marketSyncMs)
    alertRefreshTimer = setInterval(() => {
      loadAlerts()
    }, plan.alertsSyncMs)
    klineRefreshTimer = setInterval(() => {
      loadKlineData()
    }, plan.klineSyncMs)
  }

  watch(wsConnected, () => {
    syncCoreRealtimeSubscriptions()
    startDashboardRefreshTimers()
  })

  onMounted(async () => {
    try {
      await loadDashboardSources()
    } catch (e) {
      loadError.value = e.message || '初始数据加载失败'
    } finally {
      initialLoading.value = false
    }

    updateDateTime()

    // 时间每秒刷新
    dateTimeTimer = setInterval(updateDateTime, 1000)

    // 数据流统计高频刷新 - 2秒一次，体现实时性
    dataFlowTimer = setInterval(() => {
      updateDataFlowStats()
    }, 2000)

    // DQ趋势低频刷新 - 30秒一次
    dqTimer = setInterval(() => {
      loadDqTrend()
      loadSourceTrend()
    }, 30000)

    syncCoreRealtimeSubscriptions()
    startDashboardRefreshTimers()
  })

  onUnmounted(() => {
    if (marketRefreshTimer) {
      clearInterval(marketRefreshTimer)
    }
    if (klineRefreshTimer) {
      clearInterval(klineRefreshTimer)
    }
    if (alertRefreshTimer) {
      clearInterval(alertRefreshTimer)
    }
    if (dataFlowTimer) {
      clearInterval(dataFlowTimer)
    }
    if (dateTimeTimer) {
      clearInterval(dateTimeTimer)
    }
    if (dqTimer) {
      clearInterval(dqTimer)
    }
    Array.from(priceSubscriptions).forEach((symbol) => {
      unsubscribeFromPriceUpdate(symbol)
    })
    priceSubscriptions.clear()
  })

  return {
    initialLoading,
    loadError,
    loadWarning,
    retryLoad,
    coreData,
    dataFlow,
    dqStats,
    dqIncident,
    dqTrend,
    sourceHealth,
    sourceTrend,
    serviceStatus,
    systemStatusType,
    systemStatusText,
    currentDateTime,
    selectedSymbol,
    priceInterval,
    priceChartOption,
    klineData,
    loadKlineData,
    onSymbolsLoaded,
    changePriceInterval,
    latestAlerts,
    unreadAlertCount
  }
}
