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
} satisfies Record<string, Sample>

export type SampleName = keyof typeof SAMPLES

/** A fresh copy of a sample. */
export function sample(name: SampleName): Sample {
  return structuredClone(SAMPLES[name])
}
