import { ref, reactive, onMounted, onUnmounted, computed, watch } from 'vue'
import { useAppStore, useMarketStore } from '@/stores'
import { getMarketList, getMarketKline } from '@/api/market'
import {
  getDataFlowOverview,
  getDq,
  getDqTrend,
  getReleaseGate,
  getSourceHealth,
  getSourceTrend
} from '@/api/monitor'
import { getAlerts, getUnreadCount } from '@/api/alert'
import { parseUnreadCount } from '@/utils/unreadCountResponse'
import { formatDateTime, formatMonthDayTime, formatTimeOnly, parseDateTime } from '@/utils/datetime'
import { normalizeSymbol as normalizeSymbolUtil, parseFiniteNumber } from '@/utils/formatters'
import { isPermissionError } from '@/utils/dataState'
import { resolveDashboardRefreshPlan } from '@/utils/dashboardRefreshPolicy'
import { devError, devWarn } from '@/utils/devLog'
import { readChartTokens } from '@/assets/styles/chartTheme'
import { useTheme } from '@/composables/useTheme'
import { getConnectionStatus, subscribeToPriceUpdate } from '@/utils/websocket'

export function useDashboardWorkspace() {
  const appStore = useAppStore()
  const marketStore = useMarketStore()
  const { resolvedTheme } = useTheme()
  const dashboardChartColors = computed(() => readChartTokens(resolvedTheme.value))
  const inFlightRequests = new Map()
  // 请求属于当前页面；网络自然结束也不能恢复已卸载页面的状态或调度。
  let disposed = false
  const runExclusive = (key, task) => {
    if (disposed) return Promise.resolve(false)
    const existing = inFlightRequests.get(key)
    if (existing) return existing
    const request = Promise.resolve().then(() => (disposed ? false : task()))
    inFlightRequests.set(key, request)
    request.then(
      () => {
        if (inFlightRequests.get(key) === request) inFlightRequests.delete(key)
      },
      () => {
        if (inFlightRequests.get(key) === request) inFlightRequests.delete(key)
      }
    )
    return request
  }

  // 加载状态
  const initialLoading = ref(true)
  const pageFeedback = { errorFeedback: 'inline' }
  const sourceLabels = {
    market: '市场价格',
    kline: 'K 线',
    alerts: '预警',
    unread: '未读预警',
    overview: '数据流',
    dq: 'DQ 指标',
    health: '来源健康',
    gate: '发布门禁',
    dqTrend: 'DQ 趋势',
    sourceTrend: '多源覆盖趋势'
  }
  const sourceErrors = reactive({})
  const fatalLoadError = ref('')
  const recordSourceResult = (key, error = null) => {
    if (disposed) return
    if (error === null) delete sourceErrors[key]
    else sourceErrors[key] = isPermissionError(error) ? 'permission-denied' : 'error'
  }
  const loadError = computed(
    () =>
      fatalLoadError.value ||
      (Object.keys(sourceLabels).every((key) => sourceErrors[key])
        ? '仪表盘数据源均不可用，请检查核心服务后重试'
        : '')
  )
  const loadWarning = computed(() => {
    if (loadError.value) return ''
    const failures = Object.entries(sourceLabels)
      .filter(([key]) => sourceErrors[key])
      .map(([key, label]) =>
        sourceErrors[key] === 'permission-denied' ? `${label}（无权访问）` : label
      )
    return failures.length
      ? `部分数据暂不可用：${failures.join('、')}。其余可用数据仍保留展示；失败来源的已有数据未更新。`
      : ''
  })

  // 核心数据
  const coreData = reactive({
    btcPrice: null,
    btcChange: null,
    btcVolume: null,
    btcState: 'loading',
    btcObservedAt: null,
    ethPrice: null,
    ethChange: null,
    ethVolume: null,
    ethState: 'loading',
    ethObservedAt: null,
    activeAlerts: 0,
    newAlerts: 0,
    criticalAlerts: 0,
    highAlerts: 0,
    latestAlertTime: new Date(),
    marketRequestDurationMs: null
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
    if (appStore.systemHealth === 'healthy') return 'success'
    if (appStore.systemHealth === 'checking') return 'info'
    if (['error', 'offline'].includes(appStore.systemHealth)) return 'danger'
    return 'warning'
  })

  const systemStatusText = computed(() => {
    if (systemStatusType.value === 'success') return '已监测链路正常'
    if (systemStatusType.value === 'info') return '状态待确认'
    if (systemStatusType.value === 'danger') return '服务异常'
    return '部分降级'
  })

  const wsConnected = computed(() => appStore.wsConnected)
  const realtimeSubscriptionCount = ref(0)
  const priceSubscriptions = new Map()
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

  const quoteRevisions = { 'BTC-USDT': 0, 'ETH-USDT': 0 }
  let marketAccessDenied = false
  const corePrefix = (symbol) => ({ 'BTC-USDT': 'btc', 'ETH-USDT': 'eth' })[symbol]
  const clearCoreQuote = (symbol, state) => {
    const prefix = corePrefix(symbol)
    coreData[`${prefix}Price`] = null
    coreData[`${prefix}Change`] = null
    coreData[`${prefix}Volume`] = null
    coreData[`${prefix}ObservedAt`] = null
    coreData[`${prefix}State`] = state
    appStore.clearPrice(symbol)
  }
  const applyCoreQuote = (item) => {
    const symbol = normalizeSymbolUtil(item?.symbol)
    const prefix = corePrefix(symbol)
    if (!prefix) return false
    const price = parseFiniteNumber(item.price ?? item.lastPrice)
    const observedAt = parseDateTime(item.timestamp ?? item.updatedAt)?.getTime() ?? null
    const previousTime = coreData[`${prefix}ObservedAt`]
    // 推送与轮询共用事件时间顺序；缺时间的快照不能覆盖已知更新的行情。
    if (previousTime !== null && (observedAt === null || observedAt < previousTime)) {
      coreData[`${prefix}State`] = 'stale'
      return false
    }
    if (price === null || price <= 0) {
      clearCoreQuote(symbol, 'empty')
      return false
    }
    const change = parseFiniteNumber(item.change24h ?? item.changePercent24h ?? item.changePercent)
    const volume = parseFiniteNumber(item.volume24h ?? item.volume)
    coreData[`${prefix}Price`] = price
    coreData[`${prefix}Change`] = change
    coreData[`${prefix}Volume`] = volume !== null && volume >= 0 ? volume : null
    coreData[`${prefix}ObservedAt`] = observedAt
    coreData[`${prefix}State`] = 'success'
    quoteRevisions[symbol] += 1
    appStore.updatePrice(symbol, {
      price,
      change24h: change,
      volume24h: coreData[`${prefix}Volume`],
      timestamp: observedAt,
      source: item.source ?? null
    })
    return true
  }

  // 加载市场数据（仅后端数据源）
  const loadMarketData = () =>
    runExclusive('dashboard-market', async () => {
      const startTime = Date.now()
      const startedRevisions = { ...quoteRevisions }
      try {
        const response = await getMarketList(undefined, pageFeedback)
        if (disposed) return false
        const dataList = Array.isArray(response) ? response : response?.data
        if (!Array.isArray(dataList)) throw new Error('市场数据响应格式无效')
        recordSourceResult('market')
        marketAccessDenied = false
        coreData.marketRequestDurationMs = Date.now() - startTime
        for (const symbol of coreRealtimeSymbols) {
          // 请求期间已收到推送时，迟到的成功、空集或错误都不能回退本地报价。
          if (startedRevisions[symbol] !== quoteRevisions[symbol]) continue
          const item = dataList.find((row) => normalizeSymbolUtil(row?.symbol) === symbol)
          if (item) applyCoreQuote(item)
          else clearCoreQuote(symbol, 'empty')
        }
        appStore.updateServiceStatus(
          'api',
          coreData.marketRequestDurationMs < 2000 ? 'healthy' : 'warning'
        )
        return coreRealtimeSymbols.some(
          (symbol) => coreData[`${corePrefix(symbol)}State`] === 'success'
        )
      } catch (error) {
        if (disposed) return false
        recordSourceResult('market', error)
        devError('加载市场数据失败:', error)
        coreData.marketRequestDurationMs = null
        if (isPermissionError(error)) marketAccessDenied = true
        for (const symbol of coreRealtimeSymbols) {
          if (marketAccessDenied) clearCoreQuote(symbol, 'permission-denied')
          else if (startedRevisions[symbol] === quoteRevisions[symbol]) {
            const prefix = corePrefix(symbol)
            coreData[`${prefix}State`] = coreData[`${prefix}Price`] === null ? 'error' : 'stale'
          }
        }
        appStore.updateServiceStatus('api', 'warning')
        return false
      }
    })

  const applyRealtimeCorePrice = (payload) => {
    // 该页面的读取权限只能由后续成功的 HTTP 读取恢复，迟到推送不能撤销拒绝状态。
    if (disposed || marketAccessDenied) return
    // 推送不是 HTTP 请求，不能将上次请求耗时重置为虚构的 0ms。
    applyCoreQuote(payload)
  }

  const syncCoreRealtimeSubscriptions = () => {
    if (disposed) return
    if (!wsConnected.value && !getConnectionStatus()) {
      Array.from(priceSubscriptions.values()).forEach((subscription) => {
        subscription.unsubscribe()
      })
      priceSubscriptions.clear()
      realtimeSubscriptionCount.value = 0
      return
    }

    coreRealtimeSymbols.forEach((symbol) => {
      if (!priceSubscriptions.has(symbol)) {
        const sub = subscribeToPriceUpdate(symbol, applyRealtimeCorePrice)
        if (sub) {
          priceSubscriptions.set(symbol, sub)
        }
      }
    })

    realtimeSubscriptionCount.value = priceSubscriptions.size
  }

  // 改变价格走势时间周期
  const changePriceInterval = (interval) => {
    if (disposed) return
    priceInterval.value = interval
    loadKlineData()
  }

  const onSymbolsLoaded = (loadedSymbols) => {
    if (disposed) return
    marketStore.symbols = loadedSymbols
    loadKlineData()
  }

  // 加载K线数据（仅后端数据源）
  const loadKlineData = () => {
    const symbol = selectedSymbol.value
    const interval = priceInterval.value
    // 同一查询共享在途请求；重复轮询不能使唯一的有效响应失效。
    const isCurrent = () =>
      !disposed && symbol === selectedSymbol.value && interval === priceInterval.value
    return runExclusive(`dashboard-kline:${symbol}:${interval}`, async () => {
      let sourceAvailable = false
      try {
        let klineList = []

        // 首先尝试从后端获取
        try {
          const res = await getMarketKline(symbol, interval, 'fused', 100, pageFeedback)
          if (!isCurrent()) return false
          recordSourceResult('kline')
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
          if (!isCurrent()) return false
          recordSourceResult('kline', e)
          if (isPermissionError(e)) klineData.value = []
          devWarn('后端K线数据获取失败:', e.message)
          return false
        }

        if (klineList.length === 0) {
          devWarn(`${symbol} 后端暂无K线数据`)
        }

        if (klineList.length > 0) {
          if (!isCurrent()) return false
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
          devWarn(`${symbol} 暂无K线数据`)
          if (!isCurrent()) return false
          klineData.value = []
        }
      } catch (error) {
        if (!isCurrent()) return false
        recordSourceResult('kline', error)
        devError('加载K线数据失败:', error)
        if (klineData.value.length === 0) {
          klineData.value = []
        }
      }
      if (!isCurrent()) return false
      return sourceAvailable
    })
  }

  // 加载预警数据
  const loadAlerts = () =>
    runExclusive('dashboard-alerts', async () => {
      let sourceAvailable = false
      try {
        const res = await getAlerts(
          {
            current: 1,
            size: 10,
            orderBy: 'trigger_time',
            orderDirection: 'desc'
          },
          pageFeedback
        )
        if (disposed) return false
        recordSourceResult('alerts')
        sourceAvailable = res != null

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
          // 统计预警数量
          coreData.activeAlerts = total
          coreData.criticalAlerts = records.filter((a) => a.severity === 'CRITICAL').length
          coreData.highAlerts = records.filter((a) => a.severity === 'HIGH').length

          if (records[0] && records[0].triggerTime) {
            coreData.latestAlertTime = parseDateTime(records[0].triggerTime) || new Date()
          }
        } else {
          coreData.activeAlerts = 0
          coreData.criticalAlerts = 0
          coreData.highAlerts = 0
        }
        dataFlow.alertsGenerated = total
      } catch (error) {
        if (disposed) return false
        recordSourceResult('alerts', error)
        devError('加载预警数据失败:', error)
      }
      // 未读数由独立端点提供，列表失败或分页都不能替代其实际结果。
      try {
        const unreadRes = await getUnreadCount(pageFeedback)
        if (disposed) return false
        const unreadValue = parseUnreadCount(unreadRes)
        recordSourceResult('unread')
        coreData.newAlerts = unreadValue
        appStore.setUnreadCount(unreadValue)
      } catch (unreadError) {
        if (disposed) return false
        recordSourceResult('unread', unreadError)
        devWarn('获取未读预警数量失败，保留现有计数:', unreadError)
      }
      return sourceAvailable
    })

  // 更新数据流统计 - 从后端获取真实数据
  const updateDataFlowStats = () =>
    runExclusive('dashboard-data-flow', async () => {
      let sourceAvailable = false
      try {
        const overview = await getDataFlowOverview(pageFeedback)
        if (disposed) return false
        recordSourceResult('overview')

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
      } catch (error) {
        if (disposed) return false
        recordSourceResult('overview', error)
        devError('获取数据流统计失败:', error)
        appStore.updateServiceStatus('kafka', 'warning')
        appStore.updateServiceStatus('flink', 'warning')
      }

      // 独立数据源各自承担失败与恢复，概览故障不应阻断后续读取。
      try {
        const dq = await getDq(pageFeedback)
        if (disposed) return false
        recordSourceResult('dq')
        if (dq) {
          dqStats.avgScore = Number(dq.avgScore || 0)
          dqStats.missingRate = Number(dq.missingRate || 0)
          dqStats.outlierRate = Number(dq.outlierRate || 0)
          dqStats.coverage =
            dq.coverage !== undefined ? Number(dq.coverage) : 1 - dqStats.missingRate
        }
      } catch (dqError) {
        if (disposed) return false
        recordSourceResult('dq', dqError)
        devWarn('获取DQ指标失败:', dqError)
      }

      // 获取多源覆盖率健康指标
      try {
        const health = await getSourceHealth([], pageFeedback)
        if (disposed) return false
        recordSourceResult('health')
        if (health) {
          sourceHealth.globalCoverage = Number(health.globalCoverage || 0)
          sourceHealth.degradedSymbols = Number(health.degradedSymbols || 0)
          sourceHealth.healthySymbols = Number(health.healthySymbols || 0)
          sourceHealth.activeSymbols = Number(health.activeSymbols || 0)
          sourceHealth.expectedSources = Number(health.expectedSources || 3)
          sourceHealth.status = health.status || 'STARTING'
        }
      } catch (sourceError) {
        if (disposed) return false
        recordSourceResult('health', sourceError)
        devWarn('获取多源健康指标失败:', sourceError)
      }

      try {
        const releaseGate = await getReleaseGate(pageFeedback)
        if (disposed) return false
        recordSourceResult('gate')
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
        if (disposed) return false
        recordSourceResult('gate', gateError)
        dqIncident.status = 'UNKNOWN'
        dqIncident.statusReason = isPermissionError(gateError)
          ? 'releaseGate=access-denied'
          : 'releaseGate=unavailable'
        dqIncident.source = 'release-gate'
        dqIncident.sourceLabel = '发布门禁'
        devWarn('获取发布门禁DQ事件态失败:', gateError)
      }
      return sourceAvailable
    })

  const loadDqTrend = () =>
    runExclusive('dashboard-dq-trend', async () => {
      try {
        const rows = await getDqTrend(60, pageFeedback)
        if (disposed) return false
        recordSourceResult('dqTrend')
        const normalized = rows.map((row) => ({
          ts: row.ts || row.timestamp || row.time,
          avgScore: row.avg_score ?? row.avgScore ?? 0
        }))
        dqTrend.value = normalized.reverse()
        return true
      } catch (error) {
        if (disposed) return false
        recordSourceResult('dqTrend', error)
        if (isPermissionError(error)) dqTrend.value = []
        devWarn('获取DQ趋势失败:', error)
        return false
      }
    })

  const loadSourceTrend = () =>
    runExclusive('dashboard-source-trend', async () => {
      try {
        const rows = await getSourceTrend(60, pageFeedback)
        if (disposed) return false
        recordSourceResult('sourceTrend')
        const normalized = rows.map((row) => ({
          ts: row.ts || row.timestamp || row.time,
          global_coverage: row.global_coverage ?? row.globalCoverage ?? 0
        }))
        sourceTrend.value = normalized.reverse()
        return true
      } catch (error) {
        if (disposed) return false
        recordSourceResult('sourceTrend', error)
        if (isPermissionError(error)) sourceTrend.value = []
        devWarn('获取源覆盖率趋势失败:', error)
        return false
      }
    })

  const loadDashboardSources = async () => {
    await Promise.all([
      loadMarketData(),
      loadKlineData(),
      loadAlerts(),
      updateDataFlowStats(),
      loadDqTrend(),
      loadSourceTrend()
    ])
  }

  // 重新加载（错误恢复）
  const retryLoad = async () => {
    if (disposed) return
    initialLoading.value = true
    fatalLoadError.value = ''
    try {
      await loadDashboardSources()
    } catch (e) {
      if (disposed) return
      fatalLoadError.value = '数据加载失败，请稍后重试'
    } finally {
      if (!disposed) initialLoading.value = false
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
    if (disposed) return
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

  watch(dashboardRefreshPlan, () => {
    // 配置或连接状态改变时重新读取最新计划，避免定时器闭包继续使用旧间隔。
    startDashboardRefreshTimers()
  })

  onMounted(async () => {
    try {
      await loadDashboardSources()
    } catch (e) {
      if (disposed) return
      fatalLoadError.value = '初始数据加载失败，请稍后重试'
    } finally {
      if (!disposed) initialLoading.value = false
    }

    if (disposed) return
    updateDateTime()

    // 时间每秒刷新
    dateTimeTimer = setInterval(updateDateTime, 1000)

    // 数据流统计低频刷新；实时变化由 WebSocket 驱动，避免轮询洪峰触发限流。
    dataFlowTimer = setInterval(() => {
      updateDataFlowStats()
    }, 10000)

    // DQ趋势低频刷新 - 30秒一次
    dqTimer = setInterval(() => {
      loadDqTrend()
      loadSourceTrend()
    }, 30000)

    syncCoreRealtimeSubscriptions()
    startDashboardRefreshTimers()
  })

  onUnmounted(() => {
    disposed = true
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
    Array.from(priceSubscriptions.values()).forEach((subscription) => {
      subscription.unsubscribe()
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
