/**
 * 共享格式化工具函数。
 * 所有视图组件应使用此文件中的方法，避免重复实现。
 */

/**
 * 格式化价格（统一 locale 和小数位数）
 * @param {number|string} price 价格值
 * @param {number} [minFractionDigits=2] 最小小数位
 * @param {number} [maxFractionDigits=2] 最大小数位
 * @returns {string} 格式化后的价格字符串
 */
export function formatPrice(price, minFractionDigits = 2, maxFractionDigits = 2) {
  if (price == null || isNaN(price)) return '--'
  return Number(price).toLocaleString('en-US', {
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
  if (volume == null || isNaN(volume)) return '--'
  const num = Number(volume)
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
  if (change == null || isNaN(change)) return '0.00'
  return Math.abs(Number(change)).toFixed(digits)
}

/**
 * 格式化数字（通用版本，可指定小数位数）
 * @param {number|string} val 数值
 * @param {number} [digits=2] 小数位数
 * @returns {string} 格式化后的数字
 */
export function formatNumber(val, digits = 2) {
  if (val == null || isNaN(val)) return '--'
  return Number(val).toLocaleString('en-US', {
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
  if (num == null || isNaN(num)) return '0'
  return Math.round(Number(num)).toLocaleString('en-US')
}

/**
 * 标准化交易对符号为 BASE-QUOTE 格式
 * @param {string} rawSymbol 原始符号，如 btcusdt / BTC-USDT / BTC_USDT
 * @returns {string} 标准化后的符号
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
