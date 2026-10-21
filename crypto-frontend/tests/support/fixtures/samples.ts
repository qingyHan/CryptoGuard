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
  'alerts/statistics.ok': {
    source: ALERT_CAPTURE,
    status: 200,
    headers: traced('trace-alert-stats'),
    body: {
      code: 200,
      message: 'Success',
      data: {
        total_count: 14,
        open_count: 9,
        critical_count: 2,
        high_count: 3,
        medium_count: 4,
        low_count: 0,
        unread_count: 6,
        unreadCount: 6,
        acked_count: 3,
        resolved_count: 2,
        bySeverity: [{ severity: 'HIGH', count: 3 }],
      },
      timestamp: '2026-10-18T02:05:00Z',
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
} satisfies Record<string, Sample>

export type SampleName = keyof typeof SAMPLES

/** A fresh copy of a sample. */
export function sample(name: SampleName): Sample {
  return structuredClone(SAMPLES[name])
}
