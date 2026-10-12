import { ref, reactive, computed, onMounted, onUnmounted, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { formatNumber } from '@/utils/formatters'
import { parseDateTime } from '@/utils/datetime'
import { downsampleKlines } from '@/utils/lttb'
import { devError, devWarn } from '@/utils/devLog'
import { useMarketStore } from '@/stores'
import {
  getComprehensiveReport,
  getCorrelationAnalysis,
  getQualityReport,
  getPipelineStatus,
  getBacktestAttribution,
  getModelSignals,
  getModelDrift,
  getModelOutcomes,
  getModelOutcomeScorecard,
  getModelGovernance,
  getTimeframeConfluence,
  getRiskDecision,
  getOnChainExchangeFlow
} from '@/api/analysis'
import { getKpiReport } from '@/api/cognition'
import { getKlineData } from '@/api/market'
import { DATA_STATES, createDataState, dataStateFromResponse } from '@/utils/dataState'
import {
  applyDecisionFeedbackKpiPayload,
  createDecisionFeedbackKpiState
} from '@/features/analysis/composables/decisionFeedbackKpi'

export function useAnalysisWorkbench() {
  const unwrapObjectPayload = (payload) => {
    if (!payload || typeof payload !== 'object' || Array.isArray(payload)) return {}
    if (!Object.prototype.hasOwnProperty.call(payload, 'data')) return payload
    const data = payload.data
    return data && typeof data === 'object' && !Array.isArray(data) ? data : {}
  }
  const unwrapArrayPayload = (response, keys = []) => {
    if (Array.isArray(response)) return response
    const data = unwrapObjectPayload(response)
    for (const key of keys) {
      if (Array.isArray(data[key])) return data[key]
    }
    return Array.isArray(data) ? data : []
  }
  let disposed = false
  let compareGeneration = 0
  // 状态
  const loading = ref(false)
  const initialLoading = ref(true)
  const loadError = ref(false)
  const analysisDataState = computed(() =>
    createDataState({
      state: initialLoading.value
        ? DATA_STATES.LOADING
        : loadError.value
          ? DATA_STATES.ERROR
          : marketStore.symbols.length
            ? DATA_STATES.SUCCESS
            : DATA_STATES.EMPTY,
      data: marketStore.symbols,
      errorCode: loadError.value ? 'analysis_data_unavailable' : null,
      retryable: Boolean(loadError.value)
    })
  )
  const marketStore = useMarketStore()
  // Two-way bind to Pinia for cross-view state sharing
  const selectedSymbol = computed({
    get: () => marketStore.selectedSymbol,
    set: (val) => marketStore.setSelectedSymbol(val)
  })
  // 统一使用 BASE-QUOTE 格式（与后端/数据库一致）
  const symbols = computed(() => marketStore.symbols)
  const selectedCompareSymbols = ref([...marketStore.symbols])
  const selectedModelTimeframe = ref('1m')
  const modelTimeframeOptions = ['1m', '5m', '15m', '1h']
  const DECISION_QUALITY_LOOKBACK_HOURS = 72
  const DECISION_QUALITY_WINDOW_ANCHOR = 'DECISION_TRIGGER_TS_MS'
  const PRICE_COMPARE_KLINE_LIMIT = 480
  const PRICE_COMPARE_MAX_POINTS = 240
  const timeframeToMinutes = (timeframe) => {
    const value = String(timeframe || '')
      .trim()
      .toLowerCase()
    const match = value.match(/^([0-9]{1,4})([mhd])$/)
    if (!match) return null
    const amount = Number(match[1])
    const unit = match[2]
    if (unit === 'm') return amount
    if (unit === 'h') return amount * 60
    if (unit === 'd') return amount * 1440
    return null
  }

  const onSymbolsLoaded = (loadedSymbols) => {
    marketStore.symbols = loadedSymbols
    selectedCompareSymbols.value = [...loadedSymbols]
  }

  const lastUpdateTime = ref(new Date())
  const currentPrice = ref(0)
  const attributionLoading = ref(false)
  const attributionData = ref(null)

  // 分析数据
  const trendData = reactive({ direction: '', strength: '', priceChange: 0 })
  const sentimentData = reactive({ sentiment: '', score: 0, signal: '', drivers: [] })
  const volatilityData = reactive({ current: 0, average: 0 })
  const indicators = reactive({ rsi: 0, macd: {}, bollinger: {}, kdj: {} })
  const levels = reactive({ support: [], resistance: [] })
  const correlationMatrix = ref([])
  const priceCompareData = ref({})
  const priceCompareErrors = ref({})
  const priceCompareStates = ref({})
  const dqStats = reactive({ avgScore: 0, missingRate: 0, outlierRate: 0, coverage: 0 })
  const sourceHealth = reactive({
    globalCoverage: 0,
    degradedSymbols: 0,
    healthySymbols: 0,
    activeSymbols: 0,
    status: 'STARTING'
  })
  const dqQuarantine = reactive({
    totalLast24h: 0,
    total: 0,
    affectedSymbols: 0,
    latestAt: 0,
    topReason: ''
  })
  const dqIncident = reactive({
    status: 'STARTING',
    severity: 'INFO',
    statusReason: 'not-evaluated-yet',
    recentQuarantinedEvents: 0
  })
  const dqRemediation = reactive({
    active: false,
    action: 'NONE',
    exchange: '',
    forceLoadShedding: false,
    suppressedSymbolCount: 0,
    reason: 'not-evaluated-yet'
  })
  const dqRemediationHistory = ref([])
  const dqManualOverride = reactive({
    active: false,
    action: 'AUTO',
    exchange: '',
    operator: '',
    ticketId: '',
    note: ''
  })
  const dqAcknowledgement = reactive({
    active: false,
    operator: '',
    ticketId: '',
    note: '',
    incidentStatus: 'PASS'
  })
  const dqTrend = ref([])
  const sourceTrend = ref([])
  const pipelineSnapshot = reactive({
    overallStatus: 'STARTING',
    kafkaStatus: 'STARTING',
    kafkaMessagesReceived: 0,
    kafkaLag: 0,
    flinkStatus: 'STARTING',
    flinkProcessed: 0,
    clickhouseStatus: 'STARTING',
    clickhouseRecordsWritten: 0,
    clickhouseWritesPerSecond: 0,
    clickhouseLastWriteTime: 0
  })
  const anomalyData = reactive({
    method: '',
    windowMinutes: 0,
    totalAnomalies: 0,
    priceAnomalies: [],
    volumeAnomalies: []
  })
  const modelSignals = ref([])
  const modelDrifts = ref([])
  const modelOutcomes = ref([])
  const modelOutcomeScorecards = ref([])
  const modelActiveOutcomeScorecards = ref([])
  const modelOutcomeSummary = reactive({
    hitCount: 0,
    missCount: 0,
    neutralCount: 0,
    hitRate: 0,
    avgReturnBps: 0,
    avgAlignedReturnBps: 0,
    avgMaxAdverseExcursionBps: 0,
    horizonMinutes: 0,
    pathType: 'ACTIVE',
    sampleCount: 0,
    observedOutcomeCount: 0,
    outcomeCoverage: 0,
    syntheticExposure: 0,
    metricScope: 'OBSERVED_OUTCOME',
    provenance: ''
  })
  const decisionFeedbackKpi = reactive(createDecisionFeedbackKpiState())
  const modelOutcomeRecommendation = reactive({
    status: 'NO_DATA',
    recommendedModel: '',
    reason: 'no-scorecard-data'
  })
  const modelGovernance = ref(null)
  const modelPhysicalRegistry = ref({
    physicalRegistryEnabled: false,
    ready: false,
    status: 'UNKNOWN',
    entries: [],
    audits: [],
    reasons: [],
    evaluatedAt: 0
  })
  const modelGate = reactive({
    gateStatus: 'NO_DATA',
    gateAction: 'HOLD_BASELINE',
    selectedModel: '',
    recommendedModel: '',
    switchAllowed: false
  })
  const modelGateHistory = ref([])
  const timeframeConfluence = reactive({
    symbol: '',
    status: 'INSUFFICIENT_DATA',
    signal: 'HOLD',
    dominantDirection: 'NEUTRAL',
    confidence: 0,
    availableCount: 0,
    expectedCount: 4,
    riskFlags: [],
    timeframes: []
  })
  const riskDecision = reactive({
    symbol: '',
    decisionStatus: 'WATCH_ONLY',
    riskLevel: 'UNKNOWN',
    action: 'NO_TRADE',
    side: 'FLAT',
    confidence: 0,
    reasons: [],
    riskProfile: {},
    position: {},
    orderIntent: {}
  })
  const onChainExchangeFlow = ref({
    status: 'NO_DATA',
    summary: {},
    items: [],
    evidenceSource: 'ads_onchain_exchange_flow_1h'
  })
  const systemStatus = computed(() => {
    const pipelineHealthy = ['HEALTHY', 'RUNNING'].includes(
      String(pipelineSnapshot.overallStatus || '').toUpperCase()
    )
    const dqHealthy = dqStats.avgScore >= 0.75 && sourceHealth.globalCoverage >= 0.67
    return pipelineHealthy && dqHealthy ? 'healthy' : 'warning'
  })

  const getStatusTagType = (status) => {
    switch (String(status || '').toUpperCase()) {
      case 'HEALTHY':
      case 'RUNNING':
        return 'success'
      case 'DEGRADED':
      case 'WARNING':
        return 'warning'
      case 'ERROR':
      case 'FAILED':
        return 'danger'
      default:
        return 'info'
    }
  }

  const formatStatusText = (status) => {
    switch (String(status || '').toUpperCase()) {
      case 'HEALTHY':
        return '健康'
      case 'RUNNING':
        return '运行中'
      case 'DEGRADED':
        return '降级'
      case 'WARNING':
        return '告警'
      case 'ERROR':
        return '异常'
      case 'FAILED':
        return '失败'
      case 'STARTING':
        return '启动中'
      default:
        return status || '未知'
    }
  }

  const formatAgeSeconds = (timestamp) => {
    if (!timestamp) return '-'
    const ageMs = Math.max(Date.now() - Number(timestamp), 0)
    return `${Math.round(ageMs / 1000)}s`
  }

  const toFiniteNumber = (value, fallback = 0) => {
    const numeric = Number(value)
    return Number.isFinite(numeric) ? numeric : fallback
  }

  const applyComprehensiveReport = (payload) => {
    const data = unwrapObjectPayload(payload)
    const trend = data.trend || {}
    const technicals = data.indicators || {}
    const levelData = data.levels || {}
    const sentiment = data.sentiment || {}
    const volatility = data.volatility || {}
    const anomalies = data.anomalies || {}
    const current = trend.currentPrice || levelData.currentPrice || currentPrice.value || 0

    trendData.direction = trend.direction ?? trend.trend ?? ''
    trendData.strength = trend.strength ?? 50
    if (trend.currentPrice && trend.ma20) {
      trendData.priceChange = (trend.currentPrice - trend.ma20) / trend.ma20
    } else {
      trendData.priceChange = trend.priceChange || trend.changePercent || 0
    }

    indicators.rsi = technicals.rsi ?? technicals.RSI ?? 50
    const macd = technicals.macd || technicals.MACD || {}
    indicators.macd = {
      ...macd,
      histogram: macd.histogram ?? macd.macd ?? 0
    }
    indicators.bollinger = technicals.bollinger ?? technicals.bollingerBands ?? {}
    indicators.kdj = technicals.kdj ?? technicals.KDJ ?? {}

    levels.support =
      levelData.supportLevels ?? (levelData.support != null ? [levelData.support] : [])
    levels.resistance =
      levelData.resistanceLevels ?? (levelData.resistance != null ? [levelData.resistance] : [])

    sentimentData.sentiment = sentiment.sentiment ?? 'NEUTRAL'
    sentimentData.score =
      sentiment.score ??
      sentiment.sentimentScore ??
      Math.round(sentiment.rsi ?? indicators.rsi ?? 50)
    sentimentData.signal = sentiment.signal ?? ''
    sentimentData.drivers = sentiment.drivers ?? []

    volatilityData.current = volatility.currentVolatility ?? volatility.volatility ?? 0
    volatilityData.average = volatility.averageVolatility ?? volatility.average ?? 0

    anomalyData.method = anomalies.method ?? 'EWMA/CUSUM'
    anomalyData.windowMinutes = anomalies.windowMinutes ?? 0
    anomalyData.totalAnomalies = anomalies.totalAnomalies ?? 0
    anomalyData.priceAnomalies = anomalies.priceAnomalies ?? []
    anomalyData.volumeAnomalies = anomalies.volumeAnomalies ?? []

    currentPrice.value = current
    lastUpdateTime.value = parseDateTime(data.generatedAt) || new Date()
  }

  const applyCorrelationMatrix = (payload) => {
    const data = unwrapObjectPayload(payload)
    if (Array.isArray(data.matrix)) {
      correlationMatrix.value = data.matrix
      return
    }
    correlationMatrix.value = []
  }

  const applyQualityReport = (payload) => {
    const data = unwrapObjectPayload(payload)
    const latestSource = data.latestSourceHealth || {}

    dqStats.avgScore = toFiniteNumber(data.avgDqScore, 0)
    dqStats.missingRate = toFiniteNumber(data.avgMissingRate, 0)
    dqStats.outlierRate = toFiniteNumber(data.avgOutlierRate, 0)
    dqStats.coverage = toFiniteNumber(data.avgCoverage, 0)

    sourceHealth.globalCoverage = toFiniteNumber(
      data.avgSourceCoverage ?? latestSource.global_coverage ?? latestSource.globalCoverage,
      0
    )
    sourceHealth.degradedSymbols = toFiniteNumber(
      latestSource.degraded_symbols ?? latestSource.degradedSymbols,
      0
    )
    sourceHealth.healthySymbols = toFiniteNumber(
      latestSource.healthy_symbols ?? latestSource.healthySymbols,
      0
    )
    sourceHealth.activeSymbols = toFiniteNumber(
      latestSource.active_symbols ?? latestSource.activeSymbols,
      0
    )
    sourceHealth.status = latestSource.status || 'STARTING'

    const quarantineSummary = data.quarantineSummary || {}
    const quarantineReasons = Array.isArray(data.quarantineReasons) ? data.quarantineReasons : []
    const incident = data.incident || {}
    const remediation = data.remediation || {}
    const manualOverride = data.manualOverride || {}
    const acknowledgement = data.acknowledgement || {}
    dqRemediationHistory.value = Array.isArray(data.remediationHistory)
      ? data.remediationHistory
      : []
    dqQuarantine.totalLast24h = Number(
      quarantineSummary.quarantined_last_24h || quarantineSummary.quarantinedLast24h || 0
    )
    dqQuarantine.total = Number(
      quarantineSummary.total_quarantined || quarantineSummary.totalQuarantined || 0
    )
    dqQuarantine.affectedSymbols = Number(
      quarantineSummary.affected_symbols || quarantineSummary.affectedSymbols || 0
    )
    dqQuarantine.latestAt =
      quarantineSummary.latest_quarantined_at || quarantineSummary.latestQuarantinedAt || 0
    dqQuarantine.topReason =
      quarantineReasons[0]?.reason_code || quarantineReasons[0]?.reasonCode || ''
    dqIncident.status = incident.status || 'STARTING'
    dqIncident.severity = incident.severity || 'INFO'
    dqIncident.statusReason = incident.statusReason || 'stable'
    dqIncident.recentQuarantinedEvents = Number(incident.recentQuarantinedEvents || 0)
    dqRemediation.active = Boolean(remediation.active)
    dqRemediation.action = remediation.action || 'NONE'
    dqRemediation.exchange = remediation.exchange || ''
    dqRemediation.forceLoadShedding = Boolean(remediation.forceLoadShedding)
    dqRemediation.suppressedSymbolCount = Number(remediation.suppressedSymbolCount || 0)
    dqRemediation.reason = remediation.reason || 'stable'
    dqManualOverride.active = Boolean(manualOverride.active)
    dqManualOverride.action = manualOverride.action || 'AUTO'
    dqManualOverride.exchange = manualOverride.exchange || ''
    dqManualOverride.operator = manualOverride.operator || ''
    dqManualOverride.ticketId = manualOverride.ticketId || ''
    dqManualOverride.note = manualOverride.note || ''
    dqAcknowledgement.active = Boolean(acknowledgement.active)
    dqAcknowledgement.operator = acknowledgement.operator || ''
    dqAcknowledgement.ticketId = acknowledgement.ticketId || ''
    dqAcknowledgement.note = acknowledgement.note || ''
    dqAcknowledgement.incidentStatus = acknowledgement.incidentStatus || 'PASS'

    dqTrend.value = Array.isArray(data.dqTrend) ? [...data.dqTrend].reverse() : []
    sourceTrend.value = Array.isArray(data.sourceTrend) ? [...data.sourceTrend].reverse() : []
  }

  const applyPipelineStatus = (payload) => {
    const data = unwrapObjectPayload(payload)
    const kafka = data.kafka || {}
    const flink = data.flink || {}
    const clickhouse = data.clickhouse || {}

    pipelineSnapshot.overallStatus = data.status || 'STARTING'
    pipelineSnapshot.kafkaStatus = kafka.status || 'STARTING'
    pipelineSnapshot.kafkaMessagesReceived = Number(kafka.messagesReceived || 0)
    pipelineSnapshot.kafkaLag = Number(kafka.consumerLag || kafka.lag || 0)
    pipelineSnapshot.flinkStatus = flink.status || 'STARTING'
    pipelineSnapshot.flinkProcessed = Number(flink.recordsProcessed || 0)
    pipelineSnapshot.clickhouseStatus = clickhouse.status || 'STARTING'
    pipelineSnapshot.clickhouseRecordsWritten = Number(clickhouse.recordsWritten || 0)
    pipelineSnapshot.clickhouseWritesPerSecond = Number(clickhouse.writesPerSecond || 0)
    pipelineSnapshot.clickhouseLastWriteTime = Number(clickhouse.lastWriteTime || 0)
  }

  const applyModelOutcomes = (payload) => {
    const data = unwrapObjectPayload(payload)
    modelOutcomes.value = Array.isArray(data.items) ? data.items : []
    modelOutcomeSummary.hitCount = Number(data.hitCount || 0)
    modelOutcomeSummary.missCount = Number(data.missCount || 0)
    modelOutcomeSummary.neutralCount = Number(data.neutralCount || 0)
    modelOutcomeSummary.hitRate = Number(data.hitRate || 0)
    modelOutcomeSummary.avgReturnBps = Number(data.avgReturnBps || 0)
    modelOutcomeSummary.avgAlignedReturnBps = Number(data.avgAlignedReturnBps || 0)
    modelOutcomeSummary.avgMaxAdverseExcursionBps = Number(data.avgMaxAdverseExcursionBps || 0)
    modelOutcomeSummary.horizonMinutes = Number(data.horizonMinutes || 0)
    modelOutcomeSummary.pathType = data.pathType || 'ACTIVE'
    modelOutcomeSummary.sampleCount = Number(data.sampleCount || 0)
    modelOutcomeSummary.observedOutcomeCount = Number(data.observedOutcomeCount || 0)
    modelOutcomeSummary.outcomeCoverage = Number(data.outcomeCoverage || 0)
    modelOutcomeSummary.syntheticExposure = Number(data.syntheticExposure || 0)
    modelOutcomeSummary.metricScope = data.metricScope || 'OBSERVED_OUTCOME'
    modelOutcomeSummary.provenance = data.provenance || ''
  }

  const applyDecisionFeedbackKpi = (payload) =>
    applyDecisionFeedbackKpiPayload(decisionFeedbackKpi, payload)

  const applyModelOutcomeScorecard = (payload) => {
    const data = unwrapObjectPayload(payload)
    modelOutcomeScorecards.value = Array.isArray(data.items) ? data.items : []
    modelActiveOutcomeScorecards.value = Array.isArray(data.activeItems) ? data.activeItems : []
    const recommendation = data.recommendation || {}
    const gate = data.gate || {}
    modelOutcomeRecommendation.status = recommendation.status || 'NO_DATA'
    modelOutcomeRecommendation.recommendedModel = recommendation.recommendedModel || ''
    modelOutcomeRecommendation.reason = recommendation.reason || 'no-scorecard-data'
    modelGate.gateStatus = gate.gateStatus || 'NO_DATA'
    modelGate.gateAction = gate.gateAction || 'HOLD_BASELINE'
    modelGate.selectedModel = gate.selectedModel || ''
    modelGate.recommendedModel = gate.recommendedModel || ''
    modelGate.switchAllowed = Boolean(gate.switchAllowed)
    modelGateHistory.value = Array.isArray(data.gateHistory) ? data.gateHistory : []
  }

  const applyModelGovernance = (payload) => {
    const data = unwrapObjectPayload(payload)
    modelGovernance.value = data.governance || null
    modelPhysicalRegistry.value = data.physicalRegistry || {
      physicalRegistryEnabled: false,
      ready: false,
      status: 'UNKNOWN',
      entries: [],
      audits: [],
      reasons: [],
      evaluatedAt: 0
    }
  }

  const applyTimeframeConfluence = (payload) => {
    const data = unwrapObjectPayload(payload)
    timeframeConfluence.symbol = data.symbol || selectedSymbol.value
    timeframeConfluence.status = data.status || 'INSUFFICIENT_DATA'
    timeframeConfluence.signal = data.signal || 'HOLD'
    timeframeConfluence.dominantDirection = data.dominantDirection || 'NEUTRAL'
    timeframeConfluence.confidence = Number(data.confidence || 0)
    timeframeConfluence.availableCount = Number(data.availableCount || 0)
    timeframeConfluence.expectedCount = Number(data.expectedCount || 4)
    timeframeConfluence.riskFlags = Array.isArray(data.riskFlags) ? data.riskFlags : []
    timeframeConfluence.timeframes = Array.isArray(data.timeframes) ? data.timeframes : []
  }

  const applyRiskDecision = (payload) => {
    const data = unwrapObjectPayload(payload)
    riskDecision.symbol = data.symbol || selectedSymbol.value
    riskDecision.decisionStatus = data.decisionStatus || 'WATCH_ONLY'
    riskDecision.riskLevel = data.riskLevel || 'UNKNOWN'
    riskDecision.action = data.action || 'NO_TRADE'
    riskDecision.side = data.side || 'FLAT'
    riskDecision.confidence = Number(data.confidence || 0)
    riskDecision.reasons = Array.isArray(data.reasons) ? data.reasons : []
    riskDecision.riskProfile = data.riskProfile || {}
    riskDecision.position = data.position || {}
    riskDecision.orderIntent = data.orderIntent || {}
  }

  const applyOnChainExchangeFlow = (payload) => {
    const data = unwrapObjectPayload(payload)
    onChainExchangeFlow.value = {
      status: data.summary?.status || 'NO_DATA',
      symbol: data.symbol || selectedSymbol.value,
      recentHours: Number(data.recentHours || 72),
      summary: data.summary || {},
      items: Array.isArray(data.items) ? data.items : [],
      evidenceSource: data.evidenceSource || 'ads_onchain_exchange_flow_1h'
    }
  }

  const loadPrimaryAnalysisData = async () => {
    const [reportRes, modelSignalsRes, confluenceRes, riskDecisionRes] = await Promise.allSettled([
      getComprehensiveReport(selectedSymbol.value),
      getModelSignals(selectedSymbol.value, '', 120, selectedModelTimeframe.value),
      getTimeframeConfluence(selectedSymbol.value),
      getRiskDecision(selectedSymbol.value)
    ])

    if (reportRes.status === 'fulfilled' && reportRes.value) {
      applyComprehensiveReport(reportRes.value)
    } else {
      throw reportRes.reason || new Error('综合分析报告加载失败')
    }

    if (modelSignalsRes.status === 'fulfilled' && modelSignalsRes.value) {
      modelSignals.value = unwrapArrayPayload(modelSignalsRes.value, ['items', 'signals'])
    } else {
      devWarn('加载模型信号失败:', modelSignalsRes.reason)
    }

    if (confluenceRes.status === 'fulfilled' && confluenceRes.value) {
      applyTimeframeConfluence(confluenceRes.value)
    } else {
      devWarn('加载多周期共振失败:', confluenceRes.reason)
    }

    if (riskDecisionRes.status === 'fulfilled' && riskDecisionRes.value) {
      applyRiskDecision(riskDecisionRes.value)
    } else {
      devWarn('加载实时风控决策失败:', riskDecisionRes.reason)
    }
  }

  const loadGovernanceData = async () => {
    const canLoadCorrelation = Array.isArray(symbols.value) && symbols.value.length >= 2
    const [correlationRes, qualityRes, pipelineRes, onChainRes] = await Promise.allSettled([
      canLoadCorrelation ? getCorrelationAnalysis(symbols.value, 24) : Promise.resolve(null),
      getQualityReport({ limit: 120 }),
      getPipelineStatus(),
      getOnChainExchangeFlow(selectedSymbol.value, { recentHours: 72, limit: 24 })
    ])

    if (canLoadCorrelation && correlationRes.status === 'fulfilled' && correlationRes.value) {
      applyCorrelationMatrix(correlationRes.value)
    } else if (!canLoadCorrelation) {
      correlationMatrix.value = []
    }

    if (qualityRes.status === 'fulfilled' && qualityRes.value) {
      applyQualityReport(qualityRes.value)
    } else {
      devWarn('加载质量报告失败:', qualityRes.reason)
    }

    if (pipelineRes.status === 'fulfilled' && pipelineRes.value) {
      applyPipelineStatus(pipelineRes.value)
    } else {
      devWarn('加载管道状态失败:', pipelineRes.reason)
    }

    if (onChainRes.status === 'fulfilled' && onChainRes.value) {
      applyOnChainExchangeFlow(onChainRes.value)
    } else {
      devWarn('加载链上流向证据失败:', onChainRes.reason)
    }
  }

  const loadSlowModelData = async () => {
    const [driftRes, outcomeRes, scorecardRes, governanceRes, feedbackKpiRes] =
      await Promise.allSettled([
        getModelDrift(selectedSymbol.value),
        getModelOutcomes(selectedSymbol.value),
        getModelOutcomeScorecard(selectedSymbol.value),
        getModelGovernance(selectedSymbol.value, 72),
        getKpiReport({
          symbol: selectedSymbol.value,
          decisionQualityOutcomeHorizonMinutes: timeframeToMinutes(selectedModelTimeframe.value),
          decisionQualityLookbackHours: DECISION_QUALITY_LOOKBACK_HOURS,
          decisionQualityWindowAnchor: DECISION_QUALITY_WINDOW_ANCHOR,
          paperTradingInterval: selectedModelTimeframe.value
        })
      ])

    if (driftRes.status === 'fulfilled' && driftRes.value) {
      modelDrifts.value = unwrapArrayPayload(driftRes.value, ['items', 'drifts'])
    } else {
      devWarn('加载模型漂移失败:', driftRes.reason)
    }

    if (outcomeRes.status === 'fulfilled' && outcomeRes.value) {
      applyModelOutcomes(outcomeRes.value)
    } else {
      devWarn('加载模型后验评估失败:', outcomeRes.reason)
    }

    if (scorecardRes.status === 'fulfilled' && scorecardRes.value) {
      applyModelOutcomeScorecard(scorecardRes.value)
    } else {
      devWarn('加载模型评分卡失败:', scorecardRes.reason)
    }

    if (governanceRes.status === 'fulfilled' && governanceRes.value) {
      applyModelGovernance(governanceRes.value)
    } else {
      devWarn('加载模型治理快照失败:', governanceRes.reason)
    }

    if (feedbackKpiRes.status === 'fulfilled' && feedbackKpiRes.value) {
      applyDecisionFeedbackKpi(feedbackKpiRes.value)
    } else {
      devWarn('加载告警反馈 KPI 失败:', feedbackKpiRes.reason)
    }
  }

  // 加载分析数据
  const loadAnalysisData = async ({
    includeGovernance = true,
    includeDrift = true,
    includeCompare = true,
    silent = false
  } = {}) => {
    if (!silent) {
      loading.value = true
      loadError.value = false
    }

    let primaryError = null
    try {
      await loadPrimaryAnalysisData()
    } catch (error) {
      primaryError = error
      devError('加载分析主报告失败:', error)
    }

    const sidecarTasks = []
    if (includeGovernance) {
      sidecarTasks.push(loadGovernanceData())
    }
    if (includeDrift) {
      sidecarTasks.push(loadSlowModelData())
    }
    if (includeCompare) {
      sidecarTasks.push(loadPriceCompareData())
    }
    if (sidecarTasks.length > 0) {
      await Promise.allSettled(sidecarTasks)
    }

    if (primaryError && !silent) {
      loadError.value = primaryError.message || '分析数据加载失败'
    } else if (!primaryError) {
      loadError.value = false
    }

    if (!silent) {
      loading.value = false
    }
  }

  // 加载回测归因 — called from BacktestAttributionPanel emit
  const loadAttributionById = async (runId) => {
    const id = runId?.trim()
    if (!id) {
      ElMessage.warning('请输入回测 Run ID')
      return
    }
    attributionLoading.value = true
    try {
      const res = await getBacktestAttribution(id)
      const data = unwrapObjectPayload(res)
      if (!Object.keys(data).length) {
        ElMessage.warning('未找到回测归因数据')
        attributionData.value = null
        return
      }
      attributionData.value = data
    } catch (error) {
      devWarn('加载回测归因失败:', error)
      ElMessage.error('加载回测归因失败')
      attributionData.value = null
    } finally {
      attributionLoading.value = false
    }
  }

  // 加载价格对比数据 - 使用1分钟数据
  const loadPriceCompareData = async () => {
    const generation = ++compareGeneration
    const requestedSymbols = [...selectedCompareSymbols.value]
    if (!requestedSymbols.length) {
      priceCompareData.value = {}
      priceCompareErrors.value = {}
      priceCompareStates.value = {}
      return
    }

    priceCompareStates.value = Object.fromEntries(
      requestedSymbols.map((symbol) => [symbol, createDataState()])
    )

    const promises = requestedSymbols.map(async (symbol) => {
      try {
        // 使用1m间隔，获取最近8小时数据；渲染前统一降采样，避免图表点数随窗口扩大失控。
        const res = await getKlineData(symbol, '1m', { limit: PRICE_COMPARE_KLINE_LIMIT })
        const state =
          res.dataState ||
          dataStateFromResponse(res.data || [], {
            errorCode:
              res.status === 'UNAVAILABLE' ? res.errorCode || 'market_data_unavailable' : undefined
          })
        const unavailable = [DATA_STATES.ERROR, DATA_STATES.PERMISSION_DENIED].includes(state.state)
        return {
          symbol,
          state,
          data: unavailable
            ? []
            : downsampleKlines(state.data || [], PRICE_COMPARE_MAX_POINTS) || [],
          error: unavailable ? state.errorCode || 'market_data_unavailable' : null
        }
      } catch {
        return {
          symbol,
          data: [],
          error: 'market_data_unavailable',
          state: dataStateFromResponse(null, {
            errorCode: 'market_data_unavailable',
            retryable: true
          })
        }
      }
    })

    const results = await Promise.all(promises)
    // A cleared selection or a newer request owns the chart, even if this batch finishes later.
    if (disposed || generation !== compareGeneration) return
    const chartData = {}
    const chartErrors = {}
    results.forEach((r) => {
      chartData[r.symbol] = r.data
      if (r.error) chartErrors[r.symbol] = r.error
    })
    priceCompareData.value = chartData
    priceCompareErrors.value = chartErrors
    priceCompareStates.value = Object.fromEntries(
      results.map((result) => [result.symbol, result.state])
    )
  }

  // 监听对比币种变化
  watch(selectedCompareSymbols, () => {
    loadPriceCompareData()
  })

  // 定时刷新
  let primaryRefreshTimer = null
  let governanceRefreshTimer = null
  let driftRefreshTimer = null
  let compareRefreshTimer = null

  onMounted(async () => {
    await loadAnalysisData({
      includeGovernance: true,
      includeDrift: true,
      includeCompare: true
    })
    if (disposed) return
    initialLoading.value = false

    primaryRefreshTimer = setInterval(() => {
      loadAnalysisData({
        includeGovernance: false,
        includeDrift: false,
        includeCompare: false,
        silent: true
      })
    }, 60000)

    governanceRefreshTimer = setInterval(() => {
      loadGovernanceData()
    }, 180000)

    driftRefreshTimer = setInterval(() => {
      loadSlowModelData()
    }, 300000)

    compareRefreshTimer = setInterval(() => {
      loadPriceCompareData()
    }, 120000)
  })

  onUnmounted(() => {
    disposed = true
    compareGeneration++
    if (primaryRefreshTimer) clearInterval(primaryRefreshTimer)
    if (governanceRefreshTimer) clearInterval(governanceRefreshTimer)
    if (driftRefreshTimer) clearInterval(driftRefreshTimer)
    if (compareRefreshTimer) clearInterval(compareRefreshTimer)
  })
  return {
    loading,
    initialLoading,
    loadError,
    analysisDataState,
    marketStore,
    selectedSymbol,
    symbols,
    selectedCompareSymbols,
    selectedModelTimeframe,
    modelTimeframeOptions,
    onSymbolsLoaded,
    lastUpdateTime,
    currentPrice,
    attributionLoading,
    attributionData,
    trendData,
    sentimentData,
    volatilityData,
    indicators,
    levels,
    correlationMatrix,
    priceCompareData,
    priceCompareErrors,
    priceCompareStates,
    dqStats,
    sourceHealth,
    dqQuarantine,
    dqIncident,
    dqRemediation,
    dqRemediationHistory,
    dqManualOverride,
    dqAcknowledgement,
    dqTrend,
    sourceTrend,
    pipelineSnapshot,
    anomalyData,
    modelSignals,
    modelDrifts,
    modelOutcomes,
    modelOutcomeScorecards,
    modelActiveOutcomeScorecards,
    modelOutcomeSummary,
    decisionFeedbackKpi,
    modelOutcomeRecommendation,
    modelGovernance,
    modelPhysicalRegistry,
    modelGate,
    modelGateHistory,
    timeframeConfluence,
    riskDecision,
    onChainExchangeFlow,
    systemStatus,
    formatNumber,
    getStatusTagType,
    formatStatusText,
    formatAgeSeconds,
    loadAnalysisData,
    loadAttributionById
  }
}
