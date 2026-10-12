/**
 * 前端日志收敛入口
 *
 * 设计目的：
 * 1. 生产构建（vite terser drop_console）会移除所有字面 console.* 调用，
 * 原 devError 也跟着失效——线上排障无任何日志。这里通过 globalThis.console
 * 访问 console 对象，绕过 drop_console 的字面匹配，error/warn 总是保留。
 * 2. 后续接入 Sentry / 内部上报时只需替换 reportError 实现，无需散落改 console。
 *
 * 推荐用法：
 * import { devLog, devWarn, devError, reportError } from '@/utils/devLog'
 * devLog(...)        // dev 输出，prod 静默（无侧效）
 * devWarn(...)       // dev+prod 都输出
 * devError(...)      // dev+prod 都输出 + 自动 reportError
 */

const isDev = import.meta.env.DEV

// 必须用 globalThis.console 间接访问，绕过 terser drop_console 的字面匹配
const c = globalThis.console

/** @param {unknown[]} args */
export const devLog = (...args) => {
  if (isDev && c) c.log('[DEV]', ...args)
}

/** @param {unknown[]} args */
export const devWarn = (...args) => {
  if (c && c.warn) c.warn('[WARN]', ...args)
}

/** @param {unknown[]} args */
export const devError = (...args) => {
  if (c && c.error) c.error('[ERROR]', ...args)
  // 默认把 devError 也归集到 reportError，避免散落上报点
  try {
    reportError(args[0], args.slice(1))
  } catch (_) {
    /* noop */
  }
}

/**
 * 异常上报钩子。后续可在 main.js 注入 Sentry / 自有上报器：
 * window.__errorReporter = (err, ctx) => sentryClient.captureException(err, ctx)
 */
/** @param {unknown} error @param {unknown} context */
export function reportError(error, context) {
  try {
    const reporter = typeof window !== 'undefined' ? window.__errorReporter : null
    if (typeof reporter === 'function') {
      reporter(error, context)
    }
  } catch (_) {
    /* noop */
  }
}

export default {
  log: devLog,
  warn: devWarn,
  error: devError,
  reportError
}
