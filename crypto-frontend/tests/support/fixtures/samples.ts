/**
 * Backend responses shared by the component tests (MSW) and the end-to-end tests (Playwright route
 * interception), so both speak to the same backend. Every sample names where its shape comes from:
 * a capture from a running backend, or — until one is available — the backend source that produces
 * it. Samples are returned as fresh copies, so a test may change one without affecting another.
 */

export interface Sample {
  /** Where the shape comes from: a capture, or the backend source that produces it. */
  source: string
  status: number
  /** Response headers; the backend sends the request's trace id as `X-Trace-Id` (TraceIdMdcFilter). */
  headers: Readonly<Record<string, string>>
  body: unknown
}

const AUTH_CONTROLLER =
  'crypto-api-service AuthController + AuthTokenResponse/AuthUserProfile + ApiResponse (source, not a capture)'
const EXCEPTION_HANDLER = 'crypto-api-service GlobalExceptionHandler.handleAuthentication (source, not a capture)'
const MARKET_PRICE =
  'crypto-api-service MarketRealtimeController.getPrice (source=fused) + collector FusionPriceEngine snapshot (source, not a capture)'
const ALERT_CONTROLLER = 'crypto-api-service AlertController.getUnreadCount + ApiResponse (source, not a capture)'

/** A rolling-trust snapshot as the collector writes it (FusionPriceEngine.RollingTrust). */
const rolling = (score: number) => ({
  status: 'CURRENT',
  score,
  windowEnd: 1_760_752_740_000,
  evaluatedAt: 1_760_752_745_000,
  maxAgeMs: 300_000,
  effectiveFactor: score,
})

/**
 * BTC from the three exchanges the collector reads (Binance, OKX, Bybit): Binance adopted, OKX
 * down-weighted, Bybit excluded (combined trust ≤ 0.2, so no price).
 */
const btcSnapshot = {
  source: 'fused',
  symbol: 'BTC-USDT',
  price: 67412.5,
  quoteOrigin: 'FUSED_SNAPSHOT',
  changePercent: 0.05,
  timestamp: '2026-10-18T02:05:00Z',
  sourcePrices: { binance: 67418.2, okx: 67409.8 },
  sourceWeights: { binance: 0.62, okx: 0.38 },
  sourceTrust: { binance: 1, okx: 0.62, bybit: 0.15 },
  sourceRollingTrust: { binance: rolling(1), okx: rolling(0.62), bybit: rolling(0.15) },
  sourceEventTimes: { binance: 1_760_753_099_200, okx: 1_760_753_099_100 },
  confidence: 0.93,
  selectedSourceCount: 3,
  connectedSourceCount: 2,
  sourceCoverage: 0.6667,
  missingSources: ['bybit'],
}

const ANALYSIS_CAPTURE =
  'crypto-api-service AnalysisAdvancedController / AnalysisController (capture 2026-10-20, values set for tests)'

/** A model signal row as the backend lists it (ClickHouse model_signals). */
const signalRow = (ts: string, signal: string, score: number) => ({
  std_symbol: 'BTC-USDT',
  timeframe: '1m',
  ts,
  model_name: 'rule-baseline',
  signal,
  score,
  gate_status: 'BASELINE_LOCKED',
})

const FUNDING_SOURCE =
  'crypto-api-service FundingRateController + FundingRateSnapshot (NO_SAMPLE captured 2026-10-20; OBSERVED from source)'

/** One hourly funding fact as FundingRateSnapshot serializes it (LocalDateTime as UTC text without a zone). */
const fundingFact = (bucketTime: string | null, fundingRate: number, basisRate: number | null) => ({
  exchange: 'binance',
  stdSymbol: 'BTC-USDT',
  exchangeSymbol: 'BTCUSDT',
  bucketTime,
  observedAt: bucketTime,
  fundingIntervalHours: 8,
  fundingRate,
  annualizedRate: fundingRate * 1095,
  markPrice: 67420.5,
  indexPrice: 67412.4,
  basis: 8.1,
  basisRate,
  nextFundingTime: '2026-10-18T08:00:00',
  source: 'premiumIndex',
  processedAt: bucketTime,
})

const MARKET_LIST =
  'crypto-api-service MarketRealtimeController.getMarketList (capture 2026-10-20, values set for tests)'
const USER_SYMBOLS = 'crypto-api-service UserSymbolController.getSymbols (capture 2026-10-20)'

/** Four tracked pairs: BTC up, ETH down, BNB unchanged, SOL without a 24-hour change. */
const marketList = [
  {
    symbol: 'BTC-USDT',
    price: 67412.5,
    change24h: 0.82,
    high24h: 67890.1,
    low24h: 66120.4,
    volume24h: 5036.718,
    quoteVolume24h: 410676441.69,
    timestamp: '2026-10-18T02:05:00Z',
  },
  {
    symbol: 'ETH-USDT',
    price: 3486.72,
    change24h: -1.2,
    high24h: 3540.2,
    low24h: 3460.05,
    volume24h: 57764.02,
    quoteVolume24h: 137953774.05,
    timestamp: '2026-10-18T02:05:00Z',
  },
  {
    symbol: 'BNB-USDT',
    price: 612.4,
    change24h: 0,
    high24h: 615,
    low24h: 608.3,
    volume24h: 1200.5,
    quoteVolume24h: 735000.2,
    timestamp: '2026-10-18T02:05:00Z',
  },
  { symbol: 'SOL-USDT', price: 172.35, timestamp: '2026-10-18T02:05:00Z' },
]

const MARKET_KLINE =
  'crypto-api-service MarketRealtimeController.getKline + MarketDataDTO.KlineData (source, not a capture)'

/**
 * Sixty one-minute BTC candles ending at 02:05, as the backend lists them (fields as strings, the open
 * time as an ISO instant). The path is a fixed walk, so every run sees the same chart.
 */
function btcCandles(): Record<string, unknown>[] {
  const end = Date.parse('2026-10-18T02:05:00Z')
  return Array.from({ length: 60 }, (_, index) => {
    const open = 67_300 + Math.round(Math.sin(index / 6) * 90 + index * 2)
    const close = 67_300 + Math.round(Math.sin((index + 1) / 6) * 90 + (index + 1) * 2)
    return {
      openTime: new Date(end - (59 - index) * 60_000).toISOString(),
      open: String(open),
      high: String(Math.max(open, close) + 12),
      low: String(Math.min(open, close) - 9),
      close: String(close),
      volume: '18.4',
      quoteVolume: '1240000',
      trades: 300 + (index % 7) * 40,
    }
  })
}

const AI_CONFIGURATION =
  'crypto-api-service AiConfigurationController.read (bare object, sanitised) (source, not a capture)'
const SYSTEM_CONSOLES = 'crypto-api-service SystemConsoleController.read (bare array) (source, not a capture)'
const ACCESS_DENIED = 'crypto-api-service GlobalExceptionHandler.handleAccessDenied (source, not a capture)'

/** A renewal whose user holds `roles`, for screens that depend on the server's role check. */
const renewedWithRoles = (roles: string[]) => ({
  source: AUTH_CONTROLLER,
  status: 200,
  headers: traced('trace-refresh-roles'),
  body: {
    code: 200,
    message: 'Success',
    data: {
      accessToken: 'refreshed-token-for-analyst',
      tokenType: 'Bearer',
      expiresIn: 86_400_000,
      user: { ...analyst, roles },
    },
    timestamp: '2026-10-18T02:05:00Z',
  },
})

/** The sidecar's model settings: primary complete, secondary missing its key. */
const aiConfiguration = (forcedOff: boolean) => ({
  configurationSource: 'PROCESS_SETTINGS',
  connectivity: 'NOT_TESTED',
  evidenceValidation: 'NOT_TESTED',
  forcedOff,
  canAttemptLlm: !forcedOff,
  timeoutSeconds: 30,
  maxRetries: 2,
  providers: [
    { slot: 'primary', hasEndpoint: true, hasModel: true, hasKey: true, configured: true },
    { slot: 'secondary', hasEndpoint: true, hasModel: true, hasKey: false, configured: false },
  ],
})

/** Flink probed and running with a link; Grafana without a link; Prometheus with a rejected one. */
const consoleDirectory = [
  {
    id: 'flink',
    name: 'Flink Web UI',
    status: 'RUNNING',
    checkScope: 'REQUIRED_FLINK_JOBS',
    checkedAt: 1_760_753_100_000,
    reason: 'REQUIRED_JOBS_RUNNING',
    consoleUrl: 'https://flink.example.com/',
    linkState: 'CONFIGURED',
    accessRoles: ['ROLE_ADMIN', 'ROLE_OPS'],
  },
  {
    id: 'grafana',
    name: 'Grafana',
    status: 'UNKNOWN',
    checkScope: 'NOT_CHECKED',
    checkedAt: null,
    reason: 'NO_PROBE',
    consoleUrl: null,
    linkState: 'NOT_CONFIGURED',
    accessRoles: ['ROLE_ADMIN', 'ROLE_OPS'],
  },
  {
    id: 'prometheus',
    name: 'Prometheus',
    status: 'UNKNOWN',
    checkScope: 'NOT_CHECKED',
    checkedAt: null,
    reason: 'NO_PROBE',
    consoleUrl: null,
    linkState: 'INVALID_CONFIGURATION',
    accessRoles: ['ROLE_ADMIN', 'ROLE_OPS'],
  },
]

const SERVER_ERROR = 'crypto-api-service GlobalExceptionHandler.handleException (source, not a capture)'

/** Every response carries one; `ApiResponse.traceId` is never set and absent from the JSON. */
const traced = (traceId: string): Readonly<Record<string, string>> => ({ 'X-Trace-Id': traceId })

const BACKTEST_CAPTURE =
  'capture: crypto-api-service BacktestController / BacktestRunController / AnalysisAdvancedController on the local compose stack, 2026-10-23 (MACD on BTC-USDT 1m, 2026-10-20 to 10-22)'
const BACKTEST_RESULT_CAPTURE =
  'capture: GET /backtests/runs/{runId} on the local compose stack, 2026-10-23 (MACD on BTC-USDT 1m), trimmed to the first 8 fills and 40 equity points; the metrics are as captured'

const STRATEGY_CAPTURE =
  'capture: crypto-api-service StrategyController on the local compose stack, 2026-10-23 (a throwaway user; the four seeded strategies)'

const ARBITRAGE_CAPTURE =
  'capture: crypto-api-service ArbitrageController.opportunities on the local compose stack, 2026-10-23 (no opportunity in 168 hours; the running image writes 0 for the empty averages and no latest_detected_at)'
const ARBITRAGE_SOURCE =
  'crypto-api-service ArbitrageController (normalizeSourceItems, mergeItems, buildSummary) + ClickHouseArbitrageRepository.queryArbitrageAlerts + AlertServiceImpl.toArbitrageWorkbenchItem (source, not a capture: the local stack had no opportunity, 09 M63)'

const analyst = {
  userId: 7,
  tenantId: 1,
  username: 'analyst',
  displayName: '值守分析员',
  email: 'analyst@example.com',
  roles: ['ROLE_USER'],
}

const MONITOR_CAPTURE =
  'capture: crypto-api-service DataFlowMonitorController / MonitorController on the local compose stack, 2026-10-20 (trimmed to the fields read, plus some that must be ignored)'
const ALERT_CAPTURE = 'capture: crypto-api-service AlertController on the local compose stack, 2026-10-20 (trimmed)'
const WORKSPACE_CAPTURE =
  'capture: crypto-api-service AlertController / AlertNotificationController on the local compose stack, 2026-10-21 (trimmed)'
const BRIEF_SOURCE =
  'captured record 2026-10-21 with metadata.brief and metadata.explanation in the shapes of crypto-cognition-py BriefResponse and AlertBriefService (source, not a capture: no brief was generated locally)'
const WHY_CAPTURE =
  'capture: crypto-api-service CognitionController.getWhyAnalysis on the local compose stack, 2026-10-21, sidecar down (deterministic fallback; K-line payload trimmed to 3 rows)'
const WHY_SOURCE =
  'crypto-cognition WhyResponse / EvidenceNode shapes with payloads as the sidecar tools write them, for alert 15 (source, not a capture: the local sidecar had no language model)'
const RULE_SOURCE = 'crypto-api-service AlertNotificationRoutingService.saveNotificationRule (source, not a capture)'

/** Seven required Flink jobs, as the overview lists them; `running` of them are running. */
function flinkOf(running: number) {
  const required = [
    'Trade Ingest Job',
    'DWD ETL Job',
    'Kline Aggregation Job',
    'Feature Snapshot Job',
    'Trust Score Rolling Job',
    'Dq Diagnostic & Self-Healing Job',
    'Cross Source Validator — Multi-Exchange Price Verification',
  ]
  return {
    status: running === required.length ? 'RUNNING' : 'DEGRADED',
    recordsPerSecond: 4.15,
    recordsProcessed: 112,
    requiredJobs: required,
    runningRequiredJobs: required.slice(0, running),
    runningJobCount: running,
    failedJobCount: required.length - running,
    restartingJobCount: 0,
    lastCheckpointTime: 1_760_753_040_000,
    checkpointTimeStatus: 'OBSERVED',
    hasDuplicateActiveJobs: false,
    jobs: [{ jobId: '90ed714c', name: 'Feature Snapshot Job', status: 'RUNNING', recordsPerSecond: 4.15 }],
  }
}

function pipelineOverview(running: number) {
  return {
    kafka: {
      status: 'RUNNING',
      messagesPerSecond: 228.83,
      consumerLag: 0,
      lastMessageTime: 1_760_753_099_000,
      topics: ['crypto-trades', 'crypto-trades-dwd'],
    },
    flink: flinkOf(running),
    clickhouse: {
      status: 'RUNNING',
      writesPerSecond: 52,
      recordsWritten: 390_677,
      lastWriteTime: 1_760_753_098_000,
      tableSize: '10.51 MB',
    },
    redis: { status: 'RUNNING', keysCount: 259 },
    scheduler: { status: 'RUNNING', ready: true },
    timestamp: 1_760_753_100_000,
    status: running === 7 ? 'HEALTHY' : 'DEGRADED',
  }
}

/**
 * Each exchange's connection as SourceHealthEvidenceService reports it: connected only while the
 * evidence is available, the exchange quotes pairs and its heartbeat is at most three minutes old; a
 * stale heartbeat therefore always comes with `connected: false`.
 */
const connectivity = (available: boolean, bybitAgeMs = 2400) => {
  const entry = (lastSeenAgeMs: number) => {
    const stale = lastSeenAgeMs > 180_000
    return {
      connected: available && !stale,
      activeSymbols: 4,
      lastSeenMs: 1_760_753_100_000 - lastSeenAgeMs,
      lastSeenAgeMs,
      stale,
    }
  }
  return { binance: entry(100), bybit: entry(bybitAgeMs), okx: entry(500) }
}

/** One trend row a minute for ten minutes up to 02:05 UTC, newest first, as the backend sends them. */
function trendRows(field: 'avg_score' | 'global_coverage', values: readonly number[]) {
  return values.map((value, index) => ({
    ts: `2026-10-18T02:${String(5 - index).padStart(2, '0')}:00`,
    [field]: value,
    total_events: 700_000 + index,
  }))
}

const SAMPLES = {
  'auth/login.ok': {
    source: AUTH_CONTROLLER,
    status: 200,
    headers: traced('trace-login-ok'),
    body: {
      code: 200,
      message: '登录成功',
      data: { accessToken: 'access-token-for-analyst', tokenType: 'Bearer', expiresIn: 86_400_000, user: analyst },
      timestamp: '2026-10-18T02:00:00Z',
    },
  },
  'auth/login.rejected': {
    source: EXCEPTION_HANDLER,
    status: 401,
    headers: traced('trace-login-401'),
    body: { code: 401, message: '认证失败，请重新登录', timestamp: '2026-10-18T02:00:00Z' },
  },
  'auth/refresh.ok': {
    source: AUTH_CONTROLLER,
    status: 200,
    headers: traced('trace-refresh-ok'),
    body: {
      code: 200,
      message: 'Success',
      data: { accessToken: 'refreshed-token-for-analyst', tokenType: 'Bearer', expiresIn: 86_400_000, user: analyst },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'auth/refresh.rejected': {
    source: EXCEPTION_HANDLER,
    status: 401,
    headers: traced('trace-refresh-401'),
    body: { code: 401, message: '认证失败，请重新登录', timestamp: '2026-10-18T02:05:00Z' },
  },
  'auth/me.ok': {
    source: AUTH_CONTROLLER,
    status: 200,
    headers: traced('trace-me-ok'),
    body: { code: 200, message: 'Success', data: analyst, timestamp: '2026-10-18T02:06:00Z' },
  },
  'auth/me.failed': {
    source: SERVER_ERROR,
    status: 500,
    headers: traced('trace-me-500'),
    body: { code: 500, message: '服务器内部错误，请稍后重试', timestamp: '2026-10-18T02:06:00Z' },
  },
  // ApiResponse.success("logout success", null): a null data field is left out of the JSON.
  'auth/logout.ok': {
    source: AUTH_CONTROLLER,
    status: 200,
    headers: traced('trace-logout-ok'),
    body: { code: 200, message: 'logout success', timestamp: '2026-10-18T02:10:00Z' },
  },
  'auth/logout.failed': {
    source: SERVER_ERROR,
    status: 500,
    headers: traced('trace-logout-500'),
    body: { code: 500, message: '服务器内部错误，请稍后重试', timestamp: '2026-10-18T02:10:00Z' },
  },
  'market/price.btc': {
    source: MARKET_PRICE,
    status: 200,
    headers: traced('trace-price-btc'),
    body: { code: 200, message: 'Success', data: btcSnapshot, timestamp: '2026-10-18T02:05:00Z' },
  },
  'market/price.eth': {
    source: MARKET_PRICE,
    status: 200,
    headers: traced('trace-price-eth'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        ...btcSnapshot,
        symbol: 'ETH-USDT',
        price: 3486.72,
        sourcePrices: { binance: 3486.9, okx: 3486.4, bybit: 3487.1 },
        sourceTrust: { binance: 1, okx: 1, bybit: 1 },
        sourceRollingTrust: { binance: rolling(1), okx: rolling(1), bybit: rolling(1) },
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'market/kline.btc': {
    source: MARKET_KLINE,
    status: 200,
    headers: traced('trace-kline-btc'),
    body: {
      code: 200,
      message: 'Success',
      data: { symbol: 'BTC-USDT', interval: '1m', source: 'fused', count: 60, data: btcCandles() },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'market/kline.empty': {
    source: MARKET_KLINE,
    status: 200,
    headers: traced('trace-kline-empty'),
    body: {
      code: 200,
      message: 'Success',
      data: { symbol: 'SOL-USDT', interval: '1m', source: 'fused', count: 0, data: [] },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'analysis/signals.1m': {
    source: ANALYSIS_CAPTURE,
    status: 200,
    headers: traced('trace-signals'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        symbol: 'BTC-USDT',
        timeframe: '1m',
        requestedModel: '',
        effectiveModel: 'rule-baseline',
        items: [
          signalRow('2026-10-18T02:03:30', 'SELL', 0.71),
          signalRow('2026-10-18T02:00:10', 'BUY', 0.64),
          signalRow('2026-10-18T01:58:00', 'HOLD', 0.49),
          signalRow('2026-10-18T00:30:00', 'BUY', 0.6),
        ],
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'analysis/signals.none': {
    source: ANALYSIS_CAPTURE,
    status: 200,
    headers: traced('trace-signals-none'),
    body: {
      code: 200,
      message: 'Success',
      data: { symbol: 'BTC-USDT', timeframe: '1h', effectiveModel: 'rule-baseline', items: [] },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'analysis/levels.ok': {
    source: ANALYSIS_CAPTURE,
    status: 200,
    headers: traced('trace-levels'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        symbol: 'BTC-USDT',
        pivotPoint: 67400,
        resistance: 67500,
        resistance2: 67600,
        support: 67300,
        support2: 67200,
        currentPrice: 67412.5,
        distanceToResistance: 0.13,
        distanceToSupport: 0.17,
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'market/funding.observed': {
    source: FUNDING_SOURCE,
    status: 200,
    headers: traced('trace-funding'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        symbol: 'BTC-USDT',
        latest: fundingFact('2026-10-18T02:00:00', 0.0001, 0.00012),
        history: [
          fundingFact('2026-10-18T02:00:00', 0.0001, 0.00012),
          fundingFact('2026-10-18T01:00:00', 0, null),
          fundingFact('2026-10-18T00:00:00', -0.00005, 0.0002),
          fundingFact(null, 0.0003, 0.0001),
        ],
        count: 4,
        provenance: 'OBSERVED',
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'market/funding.none': {
    source: FUNDING_SOURCE,
    status: 200,
    headers: traced('trace-funding-none'),
    body: {
      code: 200,
      message: 'Success',
      data: { symbol: 'BTC-USDT', history: [], count: 0, provenance: 'NO_SAMPLE' },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'market/funding.inconsistent': {
    source: FUNDING_SOURCE,
    status: 200,
    headers: traced('trace-funding-bad'),
    body: {
      code: 200,
      message: 'Success',
      data: { symbol: 'BTC-USDT', history: [{}], count: 2, provenance: 'OBSERVED', latest: {} },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'user/quote-currencies.ok': {
    source: USER_SYMBOLS,
    status: 200,
    headers: traced('trace-quotes'),
    body: {
      code: 200,
      message: 'Success',
      data: [
        { quoteCurrency: 'BTC', symbolCount: 3, exchangeCount: 3 },
        { quoteCurrency: 'USDC', symbolCount: 4, exchangeCount: 3 },
        { quoteCurrency: 'USDT', symbolCount: 4, exchangeCount: 3 },
      ],
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'user/symbols.invalid-pair': {
    source: USER_SYMBOLS,
    status: 400,
    headers: traced('trace-symbols-400'),
    body: { code: 400, message: '包含无效交易对: XYZ-USDT', timestamp: '2026-10-18T02:05:00Z' },
  },
  'market/list.ok': {
    source: MARKET_LIST,
    status: 200,
    headers: traced('trace-list'),
    body: { code: 200, message: 'Success', data: marketList, timestamp: '2026-10-18T02:05:00Z' },
  },
  'market/list.invalid': {
    source: MARKET_LIST,
    status: 200,
    headers: traced('trace-list-invalid'),
    body: { code: 200, message: 'Success', data: { records: marketList }, timestamp: '2026-10-18T02:05:00Z' },
  },
  'user/symbols.ok': {
    source: USER_SYMBOLS,
    status: 200,
    headers: traced('trace-symbols'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        selectedSymbols: ['BTC-USDT', 'ETH-USDT', 'BNB-USDT', 'SOL-USDT'],
        availableSymbols: [
          { symbol: 'BTC-USDT', displayName: '比特币/USDT', baseCurrency: 'BTC', quoteCurrency: 'USDT' },
          { symbol: 'ETH-USDT', displayName: '以太坊/USDT', baseCurrency: 'ETH', quoteCurrency: 'USDT' },
          { symbol: 'BNB-USDT', displayName: '币安币/USDT', baseCurrency: 'BNB', quoteCurrency: 'USDT' },
          { symbol: 'SOL-USDT', displayName: 'Solana/USDT', baseCurrency: 'SOL', quoteCurrency: 'USDT' },
        ],
        maxSelectable: 20,
        updatedAt: 1_760_753_100_000,
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'market/price.not-found': {
    source:
      'crypto-api-service MarketRealtimeController.getPrice + GlobalExceptionHandler.handleBusiness (BizCode.SYMBOL_NOT_FOUND) (source, not a capture)',
    status: 404,
    headers: traced('trace-price-missing'),
    body: { code: 30001, message: 'price not found for symbol: SOL-USDT', timestamp: '2026-10-18T02:05:00Z' },
  },
  'alerts/unread-count.ok': {
    source: ALERT_CONTROLLER,
    status: 200,
    headers: traced('trace-unread'),
    body: { code: 200, message: 'Success', data: 12, timestamp: '2026-10-18T02:05:00Z' },
  },
  'auth/refresh.admin': renewedWithRoles(['ROLE_ADMIN']),
  'auth/refresh.ops': renewedWithRoles(['ROLE_USER', 'ROLE_OPS']),
  'admin/ai.ready': {
    source: AI_CONFIGURATION,
    status: 200,
    headers: { ...traced('trace-ai'), 'Cache-Control': 'no-store' },
    body: aiConfiguration(false),
  },
  'admin/ai.forced-off': {
    source: AI_CONFIGURATION,
    status: 200,
    headers: { ...traced('trace-ai-off'), 'Cache-Control': 'no-store' },
    body: aiConfiguration(true),
  },
  'admin/ai.sidecar-off': {
    source: AI_CONFIGURATION,
    status: 503,
    headers: { ...traced('trace-ai-503'), 'Cache-Control': 'no-store' },
    body: { code: 503, reason: 'SIDECAR_DISABLED' },
  },
  'admin/consoles.ok': {
    source: SYSTEM_CONSOLES,
    status: 200,
    headers: { ...traced('trace-consoles'), 'Cache-Control': 'no-store' },
    body: consoleDirectory,
  },
  'admin/forbidden': {
    source: ACCESS_DENIED,
    status: 403,
    headers: traced('trace-forbidden'),
    body: { code: 403, message: '权限不足，拒绝访问', timestamp: '2026-10-18T02:05:00Z' },
  },
  'monitor/overview.ok': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-overview'),
    body: pipelineOverview(7),
  },
  'monitor/overview.flink-short': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-overview-short'),
    body: pipelineOverview(5),
  },
  'monitor/sources.degraded': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-sources'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        status: 'DEGRADED',
        statusReason: 'coverage-or-ratio-threshold-exceeded',
        available: true,
        globalCoverage: 0.3077,
        minHealthyCoverage: 0.666,
        healthySymbols: 4,
        degradedSymbols: 9,
        activeSymbols: 13,
        trackedSymbols: 4,
        expectedSources: 3,
        selectedSourceConnectivity: connectivity(true),
        updatedAt: 1_760_753_100_000,
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'monitor/sources.healthy': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-sources-ok'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        status: 'HEALTHY',
        available: true,
        globalCoverage: 1,
        minHealthyCoverage: 0.666,
        healthySymbols: 4,
        degradedSymbols: 0,
        activeSymbols: 4,
        selectedSourceConnectivity: connectivity(true),
        updatedAt: 1_760_753_100_000,
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'monitor/sources.mixed': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-sources-mixed'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        status: 'DEGRADED',
        available: true,
        globalCoverage: 0.5,
        minHealthyCoverage: 0.666,
        healthySymbols: 2,
        degradedSymbols: 2,
        activeSymbols: 4,
        selectedSourceConnectivity: {
          binance: { connected: true, activeSymbols: 4, lastSeenAgeMs: 100, stale: false },
          okx: { connected: false, activeSymbols: 0, lastSeenAgeMs: 240_000, stale: true },
          bybit: { connected: 'yes', activeSymbols: 4, lastSeenAgeMs: 300, stale: true },
        },
        updatedAt: 1_760_753_100_000,
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'monitor/sources.unavailable': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-sources-unavailable'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        status: 'UNKNOWN',
        statusReason: 'source-health-snapshot-stale',
        available: false,
        selectedSourceConnectivity: connectivity(false),
        updatedAt: 1_760_752_800_000,
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'monitor/dq.ok': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-dq'),
    body: {
      code: 200,
      message: 'Success',
      data: { coverage: 1, avgScore: 0.975, outlierRate: 0, missingRate: 0, timestamp: 1_760_753_100_000 },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'monitor/dq-trend.ok': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-dq-trend'),
    body: {
      code: 200,
      message: 'Success',
      data: trendRows('avg_score', [0.9916, 0.975, 1, 0.9166, 0.9833]),
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'monitor/sources-trend.ok': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-sources-trend'),
    body: {
      code: 200,
      message: 'Success',
      data: trendRows('global_coverage', [0.3077, 0.3077, 0.31, 1]),
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'monitor/trend.empty': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-trend-empty'),
    body: { code: 200, message: 'Success', data: [], timestamp: '2026-10-18T02:05:00Z' },
  },
  'monitor/incident.watch': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-incident'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        status: 'WATCH',
        escalated: true,
        severity: 'MEDIUM',
        statusReason: 'sourceHealth=DEGRADED,coverage=0.3077,degradedSymbols=9',
        reasons: ['sourceHealth=DEGRADED,coverage=0.3077,degradedSymbols=9'],
        recentQuarantinedEvents: 0,
        lifecycleStatus: 'OPEN',
        lifecycleReason: 'phase=OPEN,status=WATCH,ack-pending',
        operatorActionRequired: true,
        topReasons: [],
        updatedAt: 1_760_753_040_000,
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'monitor/incident.pass': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-incident-pass'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        status: 'PASS',
        statusReason: 'stable',
        reasons: ['stable'],
        lifecycleStatus: 'CLOSED',
        operatorActionRequired: false,
        recentQuarantinedEvents: 0,
        updatedAt: 1_760_753_040_000,
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'monitor/remediation.none': {
    source: MONITOR_CAPTURE,
    status: 200,
    headers: traced('trace-remediation'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        active: false,
        action: 'NONE',
        scope: 'NONE',
        incidentStatus: 'PASS',
        reason: 'stable',
        ttlMs: 300_000,
        expireAt: 1_760_753_400_000,
        impactedSymbols: [],
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'monitor/unavailable': {
    source: SERVER_ERROR,
    status: 500,
    headers: traced('trace-monitor-500'),
    body: { code: 500, message: '服务内部错误', timestamp: '2026-10-18T02:05:00Z' },
  },
  'alerts/page.open': {
    source: WORKSPACE_CAPTURE,
    status: 200,
    headers: traced('trace-alert-page'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        current: 1,
        size: 20,
        total: 3,
        pages: 1,
        records: [
          {
            id: 4,
            alertId: 'alert-1792480646268-22514184',
            alertType: 'WHALE_TRADE',
            symbol: 'SOL-USDT',
            severity: 'CRITICAL',
            triggerTime: '2026-10-21T03:35:26.522Z',
            currentPrice: 106.16,
            changePercent: 0,
            message: '[SOL 巨鲸交易监控] SOL-USDT最近1分钟成交额达到106876.56 USDT (阈值: 100000.00 USDT)',
            metadata: {
              dedupCount: 40,
              lastSuppressedAlertId: 'alert-1792553726522-6f8ed69',
            },
            tenantId: 1,
            sourceExchange: 'kline-1m',
            lifecycleStatus: 'OPEN',
            dedupCount: 40,
            firstSeenAt: '2026-10-20T07:17:26.268Z',
            lastSeenAt: '2026-10-21T03:35:26.522Z',
            suppressedUntil: '2026-10-21T03:40:26.524Z',
            routingChannel: 'suppressed',
            isRead: false,
            createdAt: '2026-10-20T07:17:26Z',
          },
          {
            id: 12,
            alertId: 'alert-1792490887035-9fafad87',
            alertType: 'RSI_OVERBOUGHT',
            symbol: 'BNB-USDT',
            severity: 'MEDIUM',
            triggerTime: '2026-10-21T03:33:59Z',
            currentPrice: 742.14,
            message: 'RSI超买：71.17，可能回调',
            metadata: {
              score: 32,
              confidence: 0.65,
              dedupCount: 6,
              marketScope: 'COMPOSITE_TRADES',
              lastSuppressedAlertId: 'alert-1792553652444-bf258d50',
            },
            tenantId: 1,
            sourceExchange: 'composite',
            lifecycleStatus: 'OPEN',
            dedupCount: 6,
            firstSeenAt: '2026-10-20T10:07:59Z',
            lastSeenAt: '2026-10-21T03:33:59Z',
            suppressedUntil: '2026-10-21T03:39:14.026Z',
            routingChannel: 'suppressed',
            isRead: false,
            createdAt: '2026-10-20T10:07:59Z',
          },
          {
            id: 7,
            alertId: 'alert-1792481494781-6bb231b5',
            alertType: 'VOLUME_ANOMALY',
            symbol: 'BTC-USDT',
            severity: 'MEDIUM',
            triggerTime: '2026-10-21T03:32:59Z',
            currentPrice: 82866.01,
            message: '交易量异常：交易量突增3倍以上',
            metadata: {
              score: 37,
              confidence: 0.75,
              dedupCount: 5,
              marketScope: 'COMPOSITE_TRADES',
              lastSuppressedAlertId: 'alert-1792553588791-23752536',
            },
            tenantId: 1,
            sourceExchange: 'composite',
            lifecycleStatus: 'OPEN',
            dedupCount: 5,
            firstSeenAt: '2026-10-20T07:30:59Z',
            lastSeenAt: '2026-10-21T03:32:59Z',
            suppressedUntil: '2026-10-21T03:38:08.960Z',
            routingChannel: 'suppressed',
            isRead: false,
            createdAt: '2026-10-20T07:30:59Z',
          },
        ],
        hasPrevious: false,
        hasNext: false,
      },
      timestamp: '2026-10-21T03:40:03Z',
      success: true,
    },
  },
  'alerts/detail.whale': {
    source: WORKSPACE_CAPTURE,
    status: 200,
    headers: traced('trace-alert-detail'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        id: 4,
        alertId: 'alert-1792480646268-22514184',
        alertType: 'WHALE_TRADE',
        symbol: 'SOL-USDT',
        severity: 'CRITICAL',
        triggerTime: '2026-10-21T03:35:26.522Z',
        currentPrice: 106.16,
        changePercent: 0,
        message: '[SOL 巨鲸交易监控] SOL-USDT最近1分钟成交额达到106876.56 USDT (阈值: 100000.00 USDT)',
        metadata: {
          dedupCount: 40,
          lastSuppressedAlertId: 'alert-1792553726522-6f8ed69',
        },
        tenantId: 1,
        sourceExchange: 'kline-1m',
        lifecycleStatus: 'OPEN',
        dedupCount: 40,
        firstSeenAt: '2026-10-20T07:17:26.268Z',
        lastSeenAt: '2026-10-21T03:35:26.522Z',
        suppressedUntil: '2026-10-21T03:40:26.524Z',
        routingChannel: 'suppressed',
        isRead: false,
        createdAt: '2026-10-20T07:17:26Z',
      },
      timestamp: '2026-10-21T03:40:03Z',
      success: true,
    },
  },
  'alerts/detail.with-brief': {
    source: BRIEF_SOURCE,
    status: 200,
    headers: traced('trace-alert-brief'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        id: 15,
        alertId: 'alert-1792491908099-27847aba',
        alertType: 'PRICE_SPIKE',
        symbol: 'SOL-USDT',
        severity: 'HIGH',
        triggerTime: '2026-10-21T03:35:26.522Z',
        currentPrice: 109.8,
        changePercent: 3.42,
        message: '[SOL 价格监控] SOL-USDT 5 分钟上涨 3.42%',
        metadata: {
          threshold: 3,
          windowMinutes: 5,
          previousPrice: 106.17,
          brief: {
            alertId: 'alert-1792491908099-27847aba',
            symbol: 'SOL-USDT',
            severity: 'HIGH',
            summary: 'SOL 5 分钟上涨 3.42%，同期成交额放大。',
            evidenceRefs: [
              {
                nodeId: 'brief:alert-1792491908099-27847aba:0:query_kline',
                type: 'kline',
                provenance: 'OBSERVED',
                toolName: 'query_kline',
                source: 'canonical-kline',
                observedAt: 1792491900000,
              },
              {
                nodeId: 'brief:alert-1792491908099-27847aba:1:java-alert-brief',
                type: 'alert_brief_service',
                toolName: 'alert_brief_service',
                source: 'java-api',
                provenance: 'UNKNOWN',
                originalProvenance: 'MODELLED',
                provenanceWarning: 'INVALID_PROVENANCE_NORMALIZED',
              },
            ],
            historicalHitRate: {
              sampleCount: 42,
              winRate: 0.61,
              avgReturn30m: 0.008,
            },
            recommendation: '观察 30 分钟内是否回落，勿据此下单。',
            isAdvisoryOnly: true,
            grounded: true,
            evidenceCount: 2,
            model: 'local_template_fallback',
            generatedAt: 1792491910000,
          },
          explanation: '**价格驱动**：成交额放大【短时】。',
        },
        tenantId: 1,
        sourceExchange: 'composite',
        lifecycleStatus: 'ACKED',
        dedupCount: 1,
        firstSeenAt: '2026-10-20T07:17:26.268Z',
        lastSeenAt: '2026-10-21T03:35:26.522Z',
        suppressedUntil: '2026-10-21T03:40:26.524Z',
        routingChannel: 'suppressed',
        isRead: true,
        createdAt: '2026-10-20T07:17:26Z',
        dqScore: null,
      },
      timestamp: '2026-10-21T03:40:03Z',
      success: true,
    },
  },
  'alerts/notifications.overview': {
    source: WORKSPACE_CAPTURE,
    status: 200,
    headers: traced('trace-routing'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        subscriptions: [],
        channels: [
          {
            channel: 'IN_APP_WEBSOCKET',
            enabled: true,
            status: 'READY',
          },
          {
            channel: 'WEBHOOK',
            enabled: false,
            status: 'PENDING_CONFIGURATION',
          },
          {
            channel: 'EMAIL',
            enabled: false,
            status: 'PENDING_CONFIGURATION',
          },
          {
            channel: 'TELEGRAM',
            enabled: false,
            status: 'PENDING_CONFIGURATION',
          },
        ],
        summary: {
          recentDelivered: 0,
          recentFailed: 0,
          recentSkipped: 17,
          recentPending: 0,
          unreadNotifications: 0,
          recentTotal: 17,
          retryBacklog: 0,
          externalAuditSkipped: 0,
        },
        rules: [],
        quietHours: {
          enabled: true,
          startHourUtc: 22,
          endHourUtc: 7,
          active: true,
          evaluatedAt: '2026-10-21T03:40:03.702',
        },
        fatigue: {
          threshold: 3,
          fatiguedSymbols: ['SOL-USDT', 'BNB-USDT', 'BTC-USDT', 'ETH-USDT'],
          topSymbols: [
            {
              symbol: 'SOL-USDT',
              recentCount: 6,
              fatigued: true,
            },
            {
              symbol: 'BNB-USDT',
              recentCount: 5,
              fatigued: true,
            },
            {
              symbol: 'BTC-USDT',
              recentCount: 3,
              fatigued: true,
            },
            {
              symbol: 'ETH-USDT',
              recentCount: 3,
              fatigued: true,
            },
          ],
        },
        deliveries: [
          {
            id: 34,
            alertRecordId: 15,
            alertId: 'alert-1792491908099-27847aba',
            symbol: 'SOL-USDT',
            severity: 'HIGH',
            channel: 'IN_APP_WEBSOCKET',
            deliveryStatus: 'SKIPPED',
            routingReason: 'NO_SUBSCRIBERS',
            notificationType: 'ALERT',
            createdAt: '2026-10-20T10:25:08',
          },
          {
            id: 32,
            alertRecordId: 14,
            alertId: 'alert-1792491546516-13aff721',
            symbol: 'BTC-USDT',
            severity: 'MEDIUM',
            channel: 'IN_APP_WEBSOCKET',
            deliveryStatus: 'SKIPPED',
            routingReason: 'NO_SUBSCRIBERS',
            notificationType: 'ALERT',
            createdAt: '2026-10-20T10:19:07',
          },
          {
            id: 30,
            alertRecordId: 13,
            alertId: 'alert-1792491309197-f2c99c06',
            symbol: 'SOL-USDT',
            severity: 'MEDIUM',
            channel: 'IN_APP_WEBSOCKET',
            deliveryStatus: 'SKIPPED',
            routingReason: 'NO_SUBSCRIBERS',
            notificationType: 'ALERT',
            createdAt: '2026-10-20T10:15:09',
          },
        ],
        updatedAt: '2026-10-21T03:40:03.713',
      },
      timestamp: '2026-10-21T03:40:03Z',
      success: true,
    },
  },
  'alerts/notifications.rules.empty': {
    source: WORKSPACE_CAPTURE,
    status: 200,
    headers: traced('trace-rules'),
    body: {
      code: 200,
      message: 'Success',
      data: [],
      timestamp: '2026-10-21T03:40:03Z',
      success: true,
    },
  },
  'alerts/notifications.rule.saved': {
    source: RULE_SOURCE,
    status: 200,
    headers: traced('trace-rule-saved'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        id: 3,
        tenantId: 1,
        userId: 7,
        name: '高危 Webhook',
        symbolPattern: '*',
        severityMin: 'HIGH',
        channel: 'WEBHOOK',
        enabled: true,
        quietHoursMuted: true,
        maxPerHour: 60,
        routingReason: 'RULE_MATCHED',
        createdAt: '2026-10-21T03:41:00',
        updatedAt: '2026-10-21T03:41:00',
      },
      timestamp: '2026-10-21T03:41:00Z',
      success: true,
    },
  },
  'cognition/why.fallback': {
    source: WHY_CAPTURE,
    status: 200,
    headers: traced('trace-why-fallback'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        summary:
          '[本地规则摘要] 本次收到以下待核验节点，不据此判断市场原因、相关性或信号冲突：触发事件记录（派生数据）[trigger-alert-1792480646268-22514184]、模型推理预测（派生数据）[prediction-SOL-USDT-alert-1792480646268-22514184]、K线窗口（来源标记为观测）[kline-SOL-USDT-alert-1792480646268-22514184]、量化技术特征（派生数据）[feature-SOL-USDT-alert-1792480646268-22514184]。',
        drivers: [],
        analogies: [],
        nodes: [
          {
            graphId: 'graph-alert-1792480646268-22514184',
            nodeId: 'trigger-alert-1792480646268-22514184',
            nodeType: 'MARKET_EVENT',
            payload:
              '{"eventId":"alert-1792480646268-22514184","eventType":"WHALE_TRADE","symbol":"SOL-USDT","triggerTime":"2026-10-21T03:35:26.522","message":"[SOL 巨鲸交易监控] SOL-USDT最近1分钟成交额达到106876.56 USDT (阈值: 100000.00 USDT)","payloadJson":"{\\"dedupCount\\":40,\\"dedupFingerprint\\":\\"5311304b235e288d01c9d4f86ac16b78bbc4054dbe0f74a51ae30d877263de3a\\",\\"lastSuppressedAlertId\\":\\"alert-1792553726522-6f8ed69\\"}","provenance":"DERIVED"}',
            relevanceScore: 1,
            provenance: 'DERIVED',
            createdAt: '2026-10-21T03:40:03.986',
          },
          {
            graphId: 'graph-alert-1792480646268-22514184',
            nodeId: 'prediction-SOL-USDT-alert-1792480646268-22514184',
            nodeType: 'MODEL_PREDICTION',
            payload:
              '{"symbol":"SOL-USDT","model_name":"rule-baseline","signal":"HOLD","score":0.482918,"score_semantics":"UNKNOWN","gate_status":"BASELINE_LOCKED","gate_action":"KEEP_BASELINE","recommendation_status":"KEEP_BASELINE","model_version":"rule-baseline-2026-08","feature_version":"technical-1m","ts":"2026-10-20T11:21:00Z","timeframe":"1m","source":"ads_model_signal_active_1m","provenance":"DERIVED"}',
            relevanceScore: 0.85,
            provenance: 'DERIVED',
            createdAt: '2026-10-21T03:40:04.26',
          },
          {
            graphId: 'graph-alert-1792480646268-22514184',
            nodeId: 'kline-SOL-USDT-alert-1792480646268-22514184',
            nodeType: 'KLINE_SNAPSHOT',
            payload:
              '[{"symbol":"SOL-USDT","interval":"1m","openTime":"2026-10-21 03:38:00","closeTime":"2026-10-21 03:38:59","open":106.06,"high":106.09,"low":106.0,"close":106.01,"volume":1068.071093,"quoteVolume":113250.31058931,"trades":353,"insertTime":"2026-10-21 03:38:59","valid":true,"bullish":false},{"symbol":"SOL-USDT","interval":"1m","openTime":"2026-10-21 03:37:00","closeTime":"2026-10-21 03:37:59","open":106.11,"high":106.12,"low":106.03,"close":106.05,"volume":767.843014,"quoteVolume":81435.57525037,"trades":331,"insertTime":"2026-10-21 03:37:59","valid":true,"bullish":false},{"symbol":"SOL-USDT","interval":"1m","openTime":"2026-10-21 03:36:00","closeTime":"2026-10-21 03:36:59","open":106.16,"high":106.17,"low":106.09,"close":106.11,"volume":2024.236265,"quoteVolume":214845.13020748,"trades":430,"insertTime":"2026-10-21 03:36:59","valid":true,"bullish":false}]',
            relevanceScore: 0.8,
            provenance: 'OBSERVED',
            createdAt: '2026-10-21T03:40:04.259',
          },
          {
            graphId: 'graph-alert-1792480646268-22514184',
            nodeId: 'feature-SOL-USDT-alert-1792480646268-22514184',
            nodeType: 'FEATURE',
            payload:
              '{"feature_version":"technical-1m","timeframe":"1m","feature_spec_digest":"836f7d75621701789876f9cb1bf5dcda7d5b91e83f79535d8514e00b1cfde3f5","vol":1018.48588000,"realized_volatility_20":0.0005314905,"closed_at":"2026-10-20T11:21:59","trend":"FLAT","macd":-0.017934,"macd_ratio":-0.0001722105,"rsi":42.8013,"available_at":"2026-10-20T11:22:08","ts":"2026-10-20T11:21:00"}',
            relevanceScore: 0.75,
            provenance: 'DERIVED',
            createdAt: '2026-10-21T03:40:04.26',
          },
        ],
        model: 'local_template_fallback',
        counter_evidence: [],
        collection_status: {
          CASE_HISTORY: 'EMPTY',
          MODEL_PREDICTION: 'RETURNED',
          FEATURE: 'RETURNED',
          TRADE_BURST: 'EMPTY',
          KLINE_SNAPSHOT: 'RETURNED',
          ORDERBOOK_SNAPSHOT: 'UNAVAILABLE',
          PRICE_ANOMALY: 'EMPTY',
          ON_CHAIN_EVENT: 'EMPTY',
        },
        execution_path: 'DETERMINISTIC_FALLBACK',
        degraded_reason: 'Python sidecar failure: CognitionPyException',
        tokens_in: 0,
        tokens_out: 0,
        latency_ms: 0,
        correlation_id: 'why-alert-1792480646268-22514184',
      },
      timestamp: '2026-10-21T03:40:06Z',
      success: true,
    },
  },
  'cognition/why.sidecar': {
    source: WHY_SOURCE,
    status: 200,
    headers: traced('trace-why-sidecar'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        summary:
          'SOL 5 分钟上涨 3.42% 主要由现货买盘推动[kline-SOL-USDT-15]，链上同期有大额流出[onchain:SOL:15]；盘口数据为合成[orderbook-SOL-15]，不作依据。历史上相似形态多为短暂冲高[case-2026-09-01-SOL]。另引用了一个不在图中的节点[ghost-node]。',
        drivers: [
          {
            claim: '现货买盘在 3 分钟内集中成交',
            evidence_ids: ['kline-SOL-USDT-15', 'trades-SOL-15'],
            confidence: 0.72,
          },
        ],
        counter_evidence: [
          {
            claim: '模型信号为观望，未确认方向',
            evidence_ids: ['prediction-SOL-15'],
            confidence: 0.4,
          },
        ],
        analogies: [
          {
            case_id: 'case-2026-09-01-SOL',
            post_outcome_pct: -0.012,
            outcome_status: 'MATURED',
            similarity: 0.23,
          },
        ],
        nodes: [
          {
            graphId: 'graph-alert-1792491908099-27847aba',
            nodeId: 'trigger-alert-1792491908099-27847aba',
            nodeType: 'MARKET_EVENT',
            payload:
              '{"eventId":"alert-1792491908099-27847aba","eventType":"PRICE_SPIKE","symbol":"SOL-USDT","triggerTime":"2026-10-21T03:35:26","message":"[SOL 价格监控] SOL-USDT 5 分钟上涨 3.42%"}',
            relevanceScore: 1,
            provenance: 'DERIVED',
            createdAt: '2026-10-21T03:40:04',
          },
          {
            graphId: 'graph-alert-1792491908099-27847aba',
            nodeId: 'kline-SOL-USDT-15',
            nodeType: 'KLINE_SNAPSHOT',
            payload:
              '[{"symbol":"SOL-USDT","interval":"1m","openTime":"2026-10-21 03:34:00","close":106.2},{"symbol":"SOL-USDT","interval":"1m","openTime":"2026-10-21 03:33:00","close":106.0},{"symbol":"SOL-USDT","interval":"1m","openTime":"2026-10-21 03:35:00","close":109.8}]',
            relevanceScore: 0.9,
            provenance: 'OBSERVED',
            createdAt: '2026-10-21T03:40:04',
          },
          {
            graphId: 'graph-alert-1792491908099-27847aba',
            nodeId: 'orderbook-SOL-15',
            nodeType: 'ORDERBOOK_SNAPSHOT',
            payload:
              '{"symbol":"SOL-USDT","bids":[[109.7,120],[109.6,80]],"asks":[[109.9,50],[110,30]],"observedAt":"2026-10-21T03:35:20Z","synthetic":true}',
            relevanceScore: 0.3,
            provenance: 'SYNTHETIC',
            createdAt: '2026-10-21T03:40:04',
          },
          {
            graphId: 'graph-alert-1792491908099-27847aba',
            nodeId: 'trades-SOL-15',
            nodeType: 'TRADE_BURST',
            payload:
              '[{"s":"SOL-USDT","p":"109.5","q":"12.5","m":false,"T":1792553720000},{"s":"SOL-USDT","p":"109.6","q":"4","m":true,"T":1792553721000}]',
            relevanceScore: 0.8,
            provenance: 'OBSERVED',
            createdAt: '2026-10-21T03:40:04',
          },
          {
            graphId: 'graph-alert-1792491908099-27847aba',
            nodeId: 'onchain:SOL:15',
            nodeType: 'ON_CHAIN_EVENT',
            payload:
              '[{"symbol":"SOL-USDT","amount":25000,"asset":"SOL","valueUsd":2745000,"fromAddress":"7xKXtg2CW87d97TXJSDpbD5jBkheTqA83TZRuJosgAsU","toAddress":"9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM","txHash":"5h2Lx9e1aQ","blockTime":"2026-10-21T03:34:10Z"}]',
            relevanceScore: 0.6,
            provenance: 'OBSERVED',
            createdAt: '2026-10-21T03:40:04',
          },
          {
            graphId: 'graph-alert-1792491908099-27847aba',
            nodeId: 'case-2026-09-01-SOL',
            nodeType: 'CASE_HISTORY',
            payload:
              '{"symbol":"SOL-USDT","similarity":0.23,"trigger_time":"2026-09-01 08:00:00","post_return_30m":-0.012,"featuresCount":24,"trigger_price":131.2}',
            relevanceScore: 0.5,
            provenance: 'DERIVED',
            createdAt: '2026-10-21T03:40:04',
          },
          {
            graphId: 'graph-alert-1792491908099-27847aba',
            nodeId: 'prediction-SOL-15',
            nodeType: 'MODEL_PREDICTION',
            payload:
              '{"symbol":"SOL-USDT","model_name":"rule-baseline","signal":"HOLD","score":0.482918,"score_semantics":"uncalibrated_direction_score","model_version":"rule-baseline-2026-08","ts":"2026-10-21T03:35:00Z","direction":"DOWN","confidence":0.5}',
            relevanceScore: 0.7,
            provenance: 'DERIVED',
            createdAt: '2026-10-21T03:40:04',
          },
          {
            graphId: 'graph-alert-1792491908099-27847aba',
            nodeId: 'feature-SOL-15',
            nodeType: 'FEATURE',
            payload: '{"rsi":71.2,"trend":"UP","ts":"2026-10-21T03:35:00"}',
            relevanceScore: 0.4,
            provenance: 'provenance-x',
            createdAt: '2026-10-21T03:40:04',
          },
        ],
        model: 'deepseek-chat',
        collection_status: {
          KLINE_SNAPSHOT: 'RETURNED',
          ORDERBOOK_SNAPSHOT: 'RETURNED',
          TRADE_BURST: 'RETURNED',
          ON_CHAIN_EVENT: 'RETURNED',
          FEATURE: 'RETURNED',
          CASE_HISTORY: 'RETURNED',
          MODEL_PREDICTION: 'RETURNED',
          PRICE_ANOMALY: 'TIMEOUT',
        },
        execution_path: 'SIDECAR',
        degraded_reason: null,
        tokens_in: 5120,
        tokens_out: 840,
        latency_ms: 6420,
        correlation_id: 'why-alert-1792491908099-27847aba',
      },
      timestamp: '2026-10-21T03:40:11Z',
      success: true,
    },
  },
  'alerts/latest.ok': {
    source: ALERT_CAPTURE,
    status: 200,
    headers: traced('trace-alerts'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        current: 1,
        size: 8,
        total: 2,
        pages: 1,
        records: [
          {
            id: 4,
            alertId: 'alert-1760753040000-22514184',
            alertType: 'WHALE_TRADE',
            symbol: 'SOL-USDT',
            severity: 'HIGH',
            triggerTime: '2026-10-18T02:04:00.000Z',
            currentPrice: 104.49,
            message: '[SOL 巨鲸交易监控] SOL-USDT最近1分钟成交额达到212097.63 USDT',
            lifecycleStatus: 'OPEN',
            isRead: false,
            dedupCount: 1,
          },
          {
            id: 3,
            alertId: 'alert-1760752800000-77',
            alertType: 'RSI_OVERSOLD',
            symbol: 'BTC-USDT',
            severity: 'MEDIUM',
            triggerTime: '2026-10-18T02:00:00.000Z',
            currentPrice: 67400.5,
            message: 'RSI超卖：27.99，可能反弹',
            lifecycleStatus: 'OPEN',
            isRead: true,
            dedupCount: 2,
          },
        ],
      },
      timestamp: '2026-10-18T02:05:00Z',
    },
  },
  'arbitrage/opportunities.empty': {
    source: ARBITRAGE_CAPTURE,
    status: 200,
    headers: traced('trace-arbitrage-empty'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        summary: {
          total_alerts: 0,
          unique_opportunity_count: 0,
          raw_event_count: 0,
          alerts_last_24h: 0,
          active_symbols: 0,
          avg_spread_pct: 0,
          max_spread_pct: 0,
          recent_hours: 24,
        },
        topRoutes: [],
        symbol: '',
        topSymbols: [],
        minSpreadPct: 0,
        exchange: '',
        sourceBreakdown: {
          independentJobCount: 0,
          mainlineAlertCount: 0,
          rawEventCount: 0,
          uniqueOpportunityCount: 0,
          independentJobEnabled: false,
          mainlineAlertEnabled: true,
          independentJobHasRecentData: false,
          mainlineAlertHasRecentData: false,
        },
        recentHours: 24,
        items: [],
        timestamp: 1792750776388,
      },
      timestamp: '2026-10-23T10:19:36.388995007Z',
      success: true,
    },
  },
  'arbitrage/opportunities.ok': {
    source: ARBITRAGE_SOURCE,
    status: 200,
    headers: traced('trace-arbitrage'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        symbol: '',
        exchange: '',
        minSpreadPct: 0,
        recentHours: 24,
        summary: {
          total_alerts: 4,
          unique_opportunity_count: 4,
          raw_event_count: 5,
          alerts_last_24h: 4,
          active_symbols: 4,
          avg_spread_pct: 0.38,
          max_spread_pct: 0.6,
          latest_detected_at: '2026-10-23T09:58:00',
          recent_hours: 24,
        },
        topSymbols: [
          { symbol: 'ETH-USDT', alert_count: 1, max_spread_pct: 0.6 },
          { symbol: 'BTC-USDT', alert_count: 1, max_spread_pct: 0.42 },
          { symbol: 'SOL-USDT', alert_count: 1, max_spread_pct: 0.3 },
          { symbol: 'BNB-USDT', alert_count: 1, max_spread_pct: 0.2 },
        ],
        topRoutes: [
          {
            route: 'Bybit -> OKX',
            alert_count: 1,
            avg_spread_pct: 0.6,
            max_spread_pct: 0.6,
            low_exchange: 'Bybit',
            high_exchange: 'OKX',
          },
          {
            route: 'OKX -> Binance',
            alert_count: 1,
            avg_spread_pct: 0.42,
            max_spread_pct: 0.42,
            low_exchange: 'OKX',
            high_exchange: 'Binance',
          },
          {
            route: 'Binance -> Bybit',
            alert_count: 1,
            avg_spread_pct: 0.3,
            max_spread_pct: 0.3,
            low_exchange: 'Binance',
            high_exchange: 'Bybit',
          },
          {
            route: 'OKX -> Bybit',
            alert_count: 1,
            avg_spread_pct: 0.2,
            max_spread_pct: 0.2,
            low_exchange: 'OKX',
            high_exchange: 'Bybit',
          },
        ],
        sourceBreakdown: {
          independentJobCount: 3,
          mainlineAlertCount: 2,
          rawEventCount: 5,
          uniqueOpportunityCount: 4,
          independentJobEnabled: true,
          mainlineAlertEnabled: true,
          independentJobHasRecentData: true,
          mainlineAlertHasRecentData: true,
        },
        items: [
          {
            symbol: 'BTC-USDT',
            route: 'OKX -> Binance',
            spread_pct: 0.42,
            spread: 281.8,
            net_spread_pct: 0.42,
            gross_spread_pct: 0.67,
            round_trip_cost_pct: 0.25,
            buy_leg_fee_pct: 0.1,
            sell_leg_fee_pct: 0.1,
            slippage_buffer_pct: 0.05,
            confidence: 0.77,
            duration_ms: 4200,
            high_exchange: 'Binance',
            high_price: 67480.1,
            low_exchange: 'OKX',
            low_price: 67198.3,
            exchange_count: 3,
            detected_at: '2026-10-23T09:58:00',
            source_type: 'mainline_alert',
            source_label: '主链实时套利预警',
            severity: 'MEDIUM',
            alert_id: 'alert-1792749480000-31',
            spread_basis: 'NET',
            raw_event_count: 1,
            sources: [{ source_type: 'mainline_alert', source_label: '主链实时套利预警' }],
          },
          {
            symbol: 'ETH-USDT',
            detected_at: '2026-10-23T09:40:00',
            route: 'Bybit -> OKX',
            high_exchange: 'OKX',
            high_price: 2648.2,
            low_exchange: 'Bybit',
            low_price: 2632.4,
            spread: 15.8,
            spread_pct: 0.6,
            duration_ms: 12500,
            exchange_count: 3,
            source_type: 'independent_job',
            source_label: '独立套利作业',
            spread_basis: 'GROSS',
            raw_event_count: 1,
            sources: [{ source_type: 'independent_job', source_label: '独立套利作业' }],
          },
          {
            symbol: 'SOL-USDT',
            detected_at: '2026-10-23T09:20:30',
            route: 'Binance -> Bybit',
            high_exchange: 'Bybit',
            high_price: 104.83,
            low_exchange: 'Binance',
            low_price: 104.52,
            spread: 0.31,
            spread_pct: 0.3,
            duration_ms: 2100,
            exchange_count: 2,
            source_type: 'merged',
            source_label: '独立套利作业 + 主链实时套利预警',
            spread_basis: 'GROSS',
            raw_event_count: 2,
            sources: [
              { source_type: 'independent_job', source_label: '独立套利作业' },
              { source_type: 'mainline_alert', source_label: '主链实时套利预警' },
            ],
          },
          {
            symbol: 'BNB-USDT',
            detected_at: '2026-10-23T08:00:00',
            route: 'OKX -> Bybit',
            high_exchange: 'Bybit',
            high_price: 602.4,
            low_exchange: 'OKX',
            low_price: 601.2,
            spread: 1.2,
            spread_pct: 0.2,
            duration_ms: null,
            exchange_count: null,
            source_type: 'independent_job',
            source_label: '独立套利作业',
            spread_basis: 'GROSS',
            raw_event_count: 1,
            sources: [{ source_type: 'independent_job', source_label: '独立套利作业' }],
          },
        ],
        timestamp: 1792749600000,
      },
      timestamp: '2026-10-23T10:00:00Z',
      success: true,
    },
  },
  'strategies/list.ok': {
    source: STRATEGY_CAPTURE,
    status: 200,
    headers: traced('trace-strategies'),
    body: {
      code: 200,
      message: 'Success',
      data: [
        {
          id: 3,
          strategyName: 'BNB 交易量异常检测',
          strategyType: 'VOLUME_ANOMALY',
          symbols: 'BNB-USDT',
          enabled: true,
          parameters: { baseWindow: 24, multiplier: 3 },
          triggerCount: 2,
          lastTriggerTime: '2026-10-20T07:31:36Z',
          description: '当BNB交易量超过24小时均值3倍时触发',
          tenantId: 1,
          visibility: 'PRIVATE',
          version: 1,
          createdAt: '2026-10-16T15:08:56Z',
          updatedAt: '2026-10-20T07:31:36Z',
        },
        {
          id: 1,
          strategyName: 'BTC 价格暴涨监控',
          strategyType: 'PRICE_SPIKE',
          symbols: 'BTC-USDT',
          enabled: true,
          parameters: { threshold: 5, timeWindow: 60 },
          triggerCount: 0,
          description: '当BTC价格1小时内涨幅超过5%时触发',
          tenantId: 1,
          visibility: 'PRIVATE',
          version: 1,
          createdAt: '2026-10-16T15:08:56Z',
          updatedAt: '2026-10-16T15:08:56Z',
        },
        {
          id: 2,
          strategyName: 'ETH 价格暴跌预警',
          strategyType: 'PRICE_DROP',
          symbols: 'ETH-USDT',
          enabled: true,
          parameters: { threshold: 3, timeWindow: 30 },
          triggerCount: 0,
          description: '当ETH价格30分钟内跌幅超过3%时触发',
          tenantId: 1,
          visibility: 'PRIVATE',
          version: 1,
          createdAt: '2026-10-16T15:08:56Z',
          updatedAt: '2026-10-16T15:08:56Z',
        },
        {
          id: 4,
          strategyName: 'SOL 巨鲸交易监控',
          strategyType: 'WHALE_TRADE',
          symbols: 'SOL-USDT',
          enabled: true,
          parameters: { minAmount: 100000 },
          triggerCount: 2,
          lastTriggerTime: '2026-10-20T08:29:26Z',
          description: '当SOL单笔交易金额超过10万USDT时触发',
          tenantId: 1,
          visibility: 'PRIVATE',
          version: 1,
          createdAt: '2026-10-16T15:08:56Z',
          updatedAt: '2026-10-20T08:29:26Z',
        },
      ],
      timestamp: '2026-10-23T10:19:36.588514107Z',
      success: true,
    },
  },
  'strategies/validate.ok': {
    source: STRATEGY_CAPTURE,
    status: 200,
    headers: traced('trace-strategy-validate'),
    body: {
      code: 200,
      message: 'Strategy configuration is valid',
      data: { valid: true },
      timestamp: '2026-10-23T10:19:36.818892046Z',
      success: true,
    },
  },
  'strategies/validate.refused': {
    source: STRATEGY_CAPTURE,
    status: 400,
    headers: traced('trace-strategy-validate-refused'),
    body: {
      code: 10001,
      message: 'Strategy configuration is invalid',
      timestamp: '2026-10-23T10:19:36.971269455Z',
      success: false,
    },
  },
  'strategies/created': {
    source: STRATEGY_CAPTURE,
    status: 200,
    headers: traced('trace-strategy-created'),
    body: {
      code: 200,
      message: 'Strategy created successfully',
      data: {
        id: 6,
        strategyName: 'B4 采样',
        strategyType: 'PRICE_SPIKE',
        symbols: 'BTC-USDT',
        enabled: false,
        parameters: { threshold: 5, timeWindow: 60 },
        triggerCount: 0,
        description: '',
        tenantId: 1,
        userId: 59,
        visibility: 'PRIVATE',
        version: 1,
        createdAt: '2026-10-23T10:19:37.168Z',
        updatedAt: '2026-10-23T10:19:37.168Z',
      },
      timestamp: '2026-10-23T10:19:37.183429409Z',
      success: true,
    },
  },
  'strategies/updated': {
    source: STRATEGY_CAPTURE,
    status: 200,
    headers: traced('trace-strategy-updated'),
    body: {
      code: 200,
      message: 'Strategy updated successfully',
      data: {
        id: 6,
        strategyName: 'B4 采样',
        strategyType: 'PRICE_SPIKE',
        symbols: '*',
        enabled: false,
        parameters: { threshold: 3, timeWindow: 30 },
        triggerCount: 0,
        description: '',
        tenantId: 1,
        userId: 59,
        visibility: 'PRIVATE',
        version: 1,
        createdAt: '2026-10-23T10:19:37Z',
        updatedAt: '2026-10-23T10:19:37.306Z',
      },
      timestamp: '2026-10-23T10:19:37.322758759Z',
      success: true,
    },
  },
  'strategies/toggled': {
    source: STRATEGY_CAPTURE,
    status: 200,
    headers: traced('trace-strategy-toggled'),
    body: {
      code: 200,
      message: 'Strategy enabled successfully',
      timestamp: '2026-10-23T10:19:37.264425054Z',
      success: true,
    },
  },
  'strategies/deleted': {
    source: STRATEGY_CAPTURE,
    status: 200,
    headers: traced('trace-strategy-deleted'),
    body: {
      code: 200,
      message: 'Strategy deleted successfully',
      timestamp: '2026-10-23T10:19:37.396567726Z',
      success: true,
    },
  },
  'strategies/not-found': {
    source: STRATEGY_CAPTURE,
    status: 404,
    headers: traced('trace-strategy-not-found'),
    body: { code: 10002, message: '策略配置 不存在', timestamp: '2026-10-23T10:19:37.427251434Z', success: false },
  },
  'backtests/strategies.ok': {
    source: BACKTEST_CAPTURE,
    status: 200,
    headers: traced('trace-backtest-strategies'),
    body: {
      code: 200,
      message: 'Success',
      data: [
        { name: 'MACD Cross Strategy', id: 'macd', description: '基于MACD金叉死叉的交易策略' },
        { name: 'RSI Oversold/Overbought Strategy', id: 'rsi', description: '基于RSI超买超卖的交易策略' },
        { name: 'Bollinger Bands Strategy', id: 'bollinger', description: '基于布林带突破的交易策略' },
        { name: 'KDJ Strategy', id: 'kdj', description: '基于KDJ指标的交易策略' },
      ],
      timestamp: '2026-10-23T10:19:37.457505382Z',
      success: true,
    },
  },
  'backtests/created': {
    source: BACKTEST_CAPTURE,
    status: 200,
    headers: traced('trace-backtest-created'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        profitFactor: 0.2590404602760932,
        calmarRatio: -15.966117614376858,
        totalFees: 386.2554026418598,
        dataVersion: '22bb18953d2149bc',
        finalCapital: 9545.213962979104,
        maxDrawdown: 6.263177,
        totalTrades: 21,
        sortinoRatio: -66.45628532882976,
        totalSlippage: 193.1759988286847,
        engineMode: 'BAR',
        totalReturn: -4.54786,
        runId: 'ec38359978774842b42aed75f317fb72',
        sharpeRatio: -31.30882653585615,
        dataSource: 'KLINE',
        status: 'COMPLETED',
      },
      timestamp: '2026-10-23T10:19:37.639331135Z',
      success: true,
    },
  },
  'backtests/result.ok': {
    source: BACKTEST_RESULT_CAPTURE,
    status: 200,
    headers: traced('trace-backtest-result'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        strategyName: 'MACD Cross Strategy',
        totalReturn: -4.54786,
        annualizedReturn: -99.99862062166001,
        maxDrawdown: 6.263177,
        sharpeRatio: -31.30882653585615,
        totalTrades: 21,
        winningTrades: 1,
        losingTrades: 20,
        winRate: 4.761904761904762,
        avgProfit: 1.589938,
        avgLoss: 0.3068899,
        trades: [
          {
            timestamp: 1792481940000,
            type: 'BUY',
            price: 81622.000605,
            quantity: 0.11627391,
            signal: 'MACD=-50.911022 Signal=-52.418198',
          },
          {
            timestamp: 1792482960000,
            type: 'SELL',
            price: 81485.27698,
            quantity: 0.11627391,
            profit: -34.862849864305794,
            signal: 'MACD=-26.864068 Signal=-26.328758',
          },
          {
            timestamp: 1792483200000,
            type: 'BUY',
            price: 81601.08015,
            quantity: 0.11589826,
            signal: 'MACD=-26.202367 Signal=-28.120292',
          },
          {
            timestamp: 1792483320000,
            type: 'SELL',
            price: 81416.97115,
            quantity: 0.11589826,
            profit: -40.2310871644657,
            signal: 'MACD=-30.699007 Signal=-28.255786',
          },
          {
            timestamp: 1792483920000,
            type: 'BUY',
            price: 81479.81955,
            quantity: 0.11560214,
            signal: 'MACD=-43.804638 Signal=-44.827580',
          },
          {
            timestamp: 1792485720000,
            type: 'SELL',
            price: 81504.8272,
            quantity: 0.11560214,
            profit: -15.950447617109294,
            signal: 'MACD=21.918406 Signal=22.419819',
          },
          {
            timestamp: 1792486800000,
            type: 'BUY',
            price: 81583.561395,
            quantity: 0.11526959,
            signal: 'MACD=-14.151248 Signal=-15.838920',
          },
          {
            timestamp: 1792487220000,
            type: 'SELL',
            price: 81431.264,
            quantity: 0.11526959,
            profit: -36.34596853911502,
            signal: 'MACD=-7.387981 Signal=-6.512649',
          },
        ],
        equityCurve: [
          { timestamp: 1792481220000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481280000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481340000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481400000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481460000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481520000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481580000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481640000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481700000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481760000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481820000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481880000, equity: 10000, cash: 10000, position: 0 },
          { timestamp: 1792481940000, equity: 9985.427912153, cash: 500, position: 9485.427912153 },
          { timestamp: 1792482000000, equity: 9989.8788774278, cash: 500, position: 9489.8788774278 },
          { timestamp: 1792482060000, equity: 9993.1217567777, cash: 500, position: 9493.1217567777 },
          { timestamp: 1792482120000, equity: 9988.520798159, cash: 500, position: 9488.520798159 },
          { timestamp: 1792482180000, equity: 9988.671954242, cash: 500, position: 9488.671954242 },
          { timestamp: 1792482240000, equity: 9985.776733883, cash: 500, position: 9485.776733883 },
          { timestamp: 1792482300000, equity: 9986.253456914, cash: 500, position: 9486.253456914 },
          { timestamp: 1792482360000, equity: 9983.0687145191, cash: 500, position: 9483.0687145191 },
          { timestamp: 1792482420000, equity: 9984.3419138336, cash: 500, position: 9484.3419138336 },
          { timestamp: 1792482480000, equity: 9986.695297772, cash: 500, position: 9486.695297772 },
          { timestamp: 1792482540000, equity: 9981.718774424, cash: 500, position: 9481.718774424 },
          { timestamp: 1792482600000, equity: 9986.32322126, cash: 500, position: 9486.32322126 },
          { timestamp: 1792482660000, equity: 9987.544097315, cash: 500, position: 9487.544097315 },
          { timestamp: 1792482720000, equity: 9985.799988665, cash: 500, position: 9485.799988665 },
          { timestamp: 1792482780000, equity: 9978.265439297, cash: 500, position: 9478.265439297 },
          { timestamp: 1792482840000, equity: 9982.393163102, cash: 500, position: 9482.393163102 },
          { timestamp: 1792482900000, equity: 9978.544496681, cash: 500, position: 9478.544496681 },
          { timestamp: 1792482960000, equity: 9965.137150135693, cash: 9965.137150135693, position: 0 },
          { timestamp: 1792483020000, equity: 9965.137150135693, cash: 9965.137150135693, position: 0 },
          { timestamp: 1792483080000, equity: 9965.137150135693, cash: 9965.137150135693, position: 0 },
          { timestamp: 1792483140000, equity: 9965.137150135693, cash: 9965.137150135693, position: 0 },
          { timestamp: 1792483200000, equity: 9947.210198786785, cash: 498.2568575067847, position: 9448.95334128 },
          { timestamp: 1792483260000, equity: 9939.062551108786, cash: 498.2568575067847, position: 9440.805693602 },
          { timestamp: 1792483320000, equity: 9924.90606297123, cash: 9924.90606297123, position: 0 },
          { timestamp: 1792483380000, equity: 9924.90606297123, cash: 9924.90606297123, position: 0 },
          { timestamp: 1792483440000, equity: 9924.90606297123, cash: 9924.90606297123, position: 0 },
          { timestamp: 1792483500000, equity: 9924.90606297123, cash: 9924.90606297123, position: 0 },
          { timestamp: 1792483560000, equity: 9924.90606297123, cash: 9924.90606297123, position: 0 },
        ],
        finalCapital: 9545.213962979104,
        sortinoRatio: -66.45628532882976,
        calmarRatio: -15.966117614376858,
        profitFactor: 0.2590404602760932,
        totalFees: 386.2554026418598,
        totalSlippage: 193.1759988286847,
      },
      timestamp: '2026-10-23T10:20:45.130486567Z',
      success: true,
    },
  },
  'backtests/result.missing': {
    source: BACKTEST_CAPTURE,
    status: 404,
    headers: traced('trace-backtest-missing'),
    body: { code: 40002, message: 'run not found', timestamp: '2026-10-23T10:20:45.863119398Z', success: false },
  },
  'backtests/recent.ok': {
    source: BACKTEST_CAPTURE,
    status: 200,
    headers: traced('trace-backtest-recent'),
    body: {
      code: 200,
      message: 'Success',
      data: [
        {
          runId: 'ec38359978774842b42aed75f317fb72',
          strategyType: 'MACD',
          symbol: 'BTC-USDT',
          interval: '1m',
          startTime: '2026-10-20T00:00:00',
          endTime: '2026-10-22T00:00:00',
          initialCash: 10000,
          finalCash: 9545.21396298,
          totalReturn: -4.54786,
          maxDrawdown: 6.263177,
          sharpeRatio: -31.308827,
          status: 'SUCCESS',
          createdAt: '2026-10-23T10:19:38',
        },
        {
          runId: 'be9681004cce4c8fa08417db3029e73d',
          strategyType: 'BOLLINGER',
          symbol: 'BTC-USDT',
          interval: '1m',
          startTime: '2026-10-20T00:00:00',
          endTime: '2026-10-22T00:00:00',
          initialCash: 10000,
          finalCash: 10225.44115173,
          totalReturn: 2.254412,
          maxDrawdown: 1.161336,
          sharpeRatio: 12.724983,
          status: 'SUCCESS',
          createdAt: '2026-10-23T10:19:38',
        },
      ],
      timestamp: '2026-10-23T10:20:45.455985013Z',
      success: true,
    },
  },
  'backtests/recent.empty': {
    source: BACKTEST_CAPTURE,
    status: 200,
    headers: traced('trace-backtest-recent-empty'),
    body: { code: 200, message: 'Success', data: [], timestamp: '2026-10-23T10:19:37.481359824Z', success: true },
  },
  'backtests/refused.too-long': {
    source: BACKTEST_CAPTURE,
    status: 400,
    headers: traced('trace-backtest-too-long'),
    body: {
      code: 40001,
      message: 'backtest time range cannot exceed 31 days',
      timestamp: '2026-10-23T10:19:37.668088952Z',
      success: false,
    },
  },
  'backtests/refused.no-data': {
    source: BACKTEST_CAPTURE,
    status: 400,
    headers: traced('trace-backtest-no-data'),
    body: {
      code: 40001,
      message: 'No historical data found for the specified period',
      timestamp: '2026-10-23T10:19:37.715094791Z',
      success: false,
    },
  },
  'backtests/refused.insufficient': {
    source: BACKTEST_CAPTURE,
    status: 400,
    headers: traced('trace-backtest-insufficient'),
    body: {
      code: 400,
      message: 'Insufficient data for MACD Cross Strategy backtest (need >= 34 bars, got 1)',
      timestamp: '2026-10-23T10:19:01.520871389Z',
      success: false,
    },
  },
} satisfies Record<string, Sample>

export type SampleName = keyof typeof SAMPLES

/** A fresh copy of a sample. */
export function sample(name: SampleName): Sample {
  return structuredClone(SAMPLES[name])
}
