/**
 * 共享格式化工具函数。
 * 所有视图组件应使用此文件中的方法，避免重复实现。
 */

/**
 * 只接受有限数值或非空十进制字符串；null、空串和布尔值都不是有效零。
 * @param {unknown} value
 * @returns {number|null}
 */
export function parseFiniteNumber(value) {
  if (typeof value !== 'number' && typeof value !== 'string') return null
  if (
    typeof value === 'string' &&
    !/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:e[+-]?\d+)?$/i.test(value.trim())
  )
    return null
  const number = Number(value)
  return Number.isFinite(number) ? number : null
}

/**
 * 格式化价格（统一 locale 和小数位数）
 * @param {number|string} price 价格值
 * @param {number} [minFractionDigits=2] 最小小数位
 * @param {number} [maxFractionDigits=2] 最大小数位
 * @returns {string} 格式化后的价格字符串
 */
export function formatPrice(price, minFractionDigits = 2, maxFractionDigits = 2) {
  const numericPrice = Number(price)
  if (price == null || !Number.isFinite(numericPrice)) return '--'
  return numericPrice.toLocaleString('en-US', {
    minimumFractionDigits: minFractionDigits,
    maximumFractionDigits: maxFractionDigits
  })
}

/**
 * 格式化成交量（大数自动缩写为 K / M / B）
 * @param {number|string} volume 成交量
 * @returns {string} 格式化后的成交量
 */
export function formatVolume(volume) {
  const num = Number(volume)
  if (volume == null || !Number.isFinite(num)) return '--'
  if (num >= 1_000_000_000) return (num / 1_000_000_000).toFixed(2) + 'B'
  if (num >= 1_000_000) return (num / 1_000_000).toFixed(2) + 'M'
  if (num >= 1_000) return (num / 1_000).toFixed(2) + 'K'
  return num.toFixed(2)
}

/**
 * 格式化百分比变化值
 * @param {number|string} change 变化百分比
 * @param {number} [digits=2] 小数位数
 * @returns {string} 格式化后的百分比（不含 % 号）
 */
export function formatChange(change, digits = 2) {
  const numericChange = Number(change)
  if (change == null || !Number.isFinite(numericChange)) return '0.00'
  return Math.abs(numericChange).toFixed(digits)
}

/**
 * 格式化数字（通用版本，可指定小数位数）
 * @param {number|string} val 数值
 * @param {number} [digits=2] 小数位数
 * @returns {string} 格式化后的数字
 */
export function formatNumber(val, digits = 2) {
  const numericValue = Number(val)
  if (val == null || !Number.isFinite(numericValue)) return '--'
  return numericValue.toLocaleString('en-US', {
    minimumFractionDigits: digits,
    maximumFractionDigits: digits
  })
}

/**
 * 格式化整数（通常用于吞吐量、计数等）
 * @param {number|string} num 数值
 * @returns {string} 格式化后的整数
 */
export function formatInteger(num) {
  const numericValue = Number(num)
  if (num == null || !Number.isFinite(numericValue)) return '0'
  return Math.round(numericValue).toLocaleString('en-US')
}

/**
 * 标准化交易对符号为 BASE-QUOTE 格式
 * @param {string} rawSymbol 原始符号，如 btcusdt / BTC-USDT / BTC_USDT
 * @returns {string} 标准化后的符号
 */
/**
 * Normalize exchange symbol separators and casing for the frontend contract.
 * @param {unknown} rawSymbol
 * @returns {string}
 */
export function normalizeSymbol(rawSymbol) {
  if (!rawSymbol) return ''
  const upper = String(rawSymbol)
    .trim()
    .toUpperCase()
    .replace(/_/g, '-')
    .replace(/\//g, '-')
    .replace(/\s+/g, '')
  if (upper.includes('-')) return upper

  const knownQuotes = ['USDT', 'USDC', 'BUSD', 'TUSD', 'DAI', 'BTC', 'ETH']
  for (const quote of knownQuotes) {
    if (upper.endsWith(quote) && upper.length > quote.length) {
      return `${upper.slice(0, -quote.length)}-${quote}`
    }
  }
  return upper
}
