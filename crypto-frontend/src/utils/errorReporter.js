/**
 * 前端错误上报通道
 * ================
 * 替代此前 main.js 里"只在控制台 warning"的占位实现。统一收敛 Vue 错误、window.onerror、
 * 未处理的 promise rejection，提供：
 *   • 结构化错误记录（scope/message/stack/url/ts/userAgent + 额外上下文）
 *   • 去重 + 节流（同一签名错误在窗口期内只上报一次，避免刷屏/雪崩）
 *   • 有界环形缓冲（最近 N 条，供调试或未来"系统异常"面板读取）
 *   • 可插拔下游：window.Sentry.captureException（若已接入）、
 *     可选 beacon 上报到 VITE_ERROR_REPORTING_URL（默认关闭，不外发任何数据）
 *
 * 设计取向：默认不向任何外部端点发送数据（隐私安全）；接入正式监控时只需配置 env 或挂载 Sentry。
 */

const MAX_BUFFER = 50
const DEDUPE_WINDOW_MS = 10_000
const devConsole = globalThis.console

const buffer = []
const lastSeen = new Map() // signature -> timestamp

/** 上报端点：仅在显式配置时启用 beacon，默认 '' = 不外发（沿用既有 VITE_ERROR_REPORTING_URL 约定） */
const REPORT_ENDPOINT = import.meta.env.VITE_ERROR_REPORTING_URL || ''

function normalize(scope, error, extra) {
  const isErr = error instanceof Error
  return {
    scope: String(scope || 'unknown'),
    message: isErr ? error.message : String(error ?? 'unknown error'),
    stack: isErr ? error.stack : undefined,
    extra: extra || undefined,
    url: typeof window !== 'undefined' ? window.location?.href : undefined,
    userAgent: typeof navigator !== 'undefined' ? navigator.userAgent : undefined,
    ts: new Date().toISOString()
  }
}

function signatureOf(record) {
  // 用 scope + message + stack 首行 作为去重签名
  const firstStackLine = (record.stack || '').split('\n')[1] || ''
  return `${record.scope}|${record.message}|${firstStackLine.trim()}`
}

function pushToBuffer(record) {
  buffer.push(record)
  if (buffer.length > MAX_BUFFER) {
    buffer.splice(0, buffer.length - MAX_BUFFER)
  }
}

function forwardToSentry(record, error) {
  try {
    const sentry = typeof window !== 'undefined' ? window.Sentry : undefined
    if (sentry && typeof sentry.captureException === 'function') {
      sentry.captureException(error instanceof Error ? error : new Error(record.message), {
        tags: { scope: record.scope },
        extra: record.extra
      })
    }
  } catch {
    /* 上报失败不得反过来抛错 */
  }
}

function forwardToBeacon(record) {
  if (!REPORT_ENDPOINT) return
  try {
    const body = JSON.stringify(record)
    if (typeof navigator !== 'undefined' && typeof navigator.sendBeacon === 'function') {
      navigator.sendBeacon(REPORT_ENDPOINT, new Blob([body], { type: 'application/json' }))
    }
  } catch {
    /* beacon 失败静默，避免二次错误 */
  }
}

/**
 * 统一前端错误上报入口。
 * @param {string} scope 来源（'vue' / 'window.onerror' / 'unhandledrejection' / 业务自定义）
 * @param {unknown} error Error 实例或任意可字符串化的错误
 * @param {object} [extra] 额外上下文（组件信息、文件名/行列等）
 */
export function reportFrontendError(scope, error, extra) {
  const record = normalize(scope, error, extra)
  const sig = signatureOf(record)
  const now = Date.now()

  const prev = lastSeen.get(sig)
  const isDuplicate = prev !== undefined && now - prev < DEDUPE_WINDOW_MS
  lastSeen.set(sig, now)

  // 始终入缓冲（即使去重，也保留最新一条供排查），但只对非重复的做下游上报
  pushToBuffer(record)
  if (isDuplicate) return

  // 开发环境保留 console 可见性
  if (import.meta.env.DEV && devConsole?.warn) {
    devConsole.warn(`[FrontendError][${record.scope}]`, record.message, record.extra || '')
  }

  forwardToSentry(record, error)
  forwardToBeacon(record)
}

/** 读取最近的错误缓冲（供调试/未来面板）。返回副本，避免外部篡改。 */
export function getRecentErrors() {
  return buffer.slice()
}

/** 清空缓冲（主要用于测试）。 */
export function clearErrorBuffer() {
  buffer.length = 0
  lastSeen.clear()
}
