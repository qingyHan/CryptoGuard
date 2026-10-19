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

/** BTC fused from five sources; Kraken down-weighted; Bitget excluded (combined trust ≤ 0.2, no price). */
const btcSnapshot = {
  source: 'fused',
  symbol: 'BTC-USDT',
  price: 67412.5,
  quoteOrigin: 'LIVE',
  changePercent: 0.82,
  timestamp: '2026-10-18T02:05:00Z',
  sourcePrices: { binance: 67418.2, okx: 67409.8, bybit: 67420.1, coinbase: 67401.0, kraken: 67455.6 },
  sourceWeights: { binance: 0.35, okx: 0.3, bybit: 0.2, coinbase: 0.1, kraken: 0.05 },
  sourceTrust: { binance: 1, okx: 1, bybit: 1, coinbase: 1, kraken: 0.62 },
  sourceRollingTrust: {
    binance: rolling(1),
    okx: rolling(1),
    bybit: rolling(1),
    coinbase: rolling(1),
    kraken: rolling(0.62),
    bitget: rolling(0.15),
  },
  sourceEventTimes: { binance: 1_760_753_099_200, okx: 1_760_753_099_100, bybit: 1_760_753_098_900 },
  confidence: 0.93,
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
} satisfies Record<string, Sample>

export type SampleName = keyof typeof SAMPLES

/** A fresh copy of a sample. */
export function sample(name: SampleName): Sample {
  return structuredClone(SAMPLES[name])
}
