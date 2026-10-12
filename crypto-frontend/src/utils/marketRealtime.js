import { parseDateTime } from './datetime'

/** @typedef {{symbol: string, price: number, change24h: number|null, timestamp: unknown}} NormalizedPrice */
/** @typedef {{items: Array<Record<string, unknown>>, previousPrices: Record<string, number>, updated: boolean, payload?: NormalizedPrice|null}} PriceMergeResult */

/** @param {unknown} rawSymbol @returns {string} */
function normalizeRealtimeSymbol(rawSymbol) {
  if (!rawSymbol) {
    return ''
  }
  return String(rawSymbol)
    .trim()
    .toUpperCase()
    .replaceAll('_', '-')
    .replaceAll('/', '-')
    .replace(/\s+/g, '')
}

/** @param {unknown} value @returns {number|null} */
function toNumericPrice(value) {
  if (value === null || value === undefined) {
    return null
  }
  if (typeof value === 'number') {
    return Number.isFinite(value) ? value : null
  }
  if (typeof value === 'string') {
    const parsed = Number(value.trim())
    return Number.isFinite(parsed) ? parsed : null
  }
  if (Array.isArray(value)) {
    if (value.length >= 2) {
      return toNumericPrice(value[1])
    }
    if (value.length === 1) {
      return toNumericPrice(value[0])
    }
    return null
  }
  if (typeof value === 'object') {
    if ('value' in value) {
      return toNumericPrice(value.value)
    }
    if ('amount' in value) {
      return toNumericPrice(value.amount)
    }
  }
  return null
}

/** @param {Record<string, unknown>|null|undefined} payload @returns {NormalizedPrice|null} */
export function normalizeRealtimePricePayload(payload) {
  const symbol = normalizeRealtimeSymbol(payload?.symbol || payload?.stdSymbol)
  const price = toNumericPrice(payload?.lastPrice ?? payload?.price ?? payload?.fusedPrice)
  if (!symbol || price === null || price <= 0) {
    return null
  }

  const change24h = toNumericPrice(payload?.change24h)
  return {
    symbol,
    price,
    change24h,
    timestamp: payload?.timestamp || null
  }
}

/** @param {Array<Record<string, unknown>>} items @param {Record<string, unknown>|null|undefined} payload @param {Record<string, number>} [previousPrices={}] @returns {PriceMergeResult} */
export function mergeRealtimePriceUpdate(items, payload, previousPrices = {}) {
  const normalizedPayload = normalizeRealtimePricePayload(payload)
  if (!normalizedPayload) {
    return {
      items,
      previousPrices,
      updated: false
    }
  }

  const nextPreviousPrices = { ...previousPrices }
  let updated = false

  const nextItems = items.map((item) => {
    const symbol = normalizeRealtimeSymbol(item?.symbol)
    if (symbol !== normalizedPayload.symbol) {
      return item
    }

    const currentTime = parseDateTime(item.timestamp)?.getTime() ?? 0
    const incomingTime = parseDateTime(normalizedPayload.timestamp)?.getTime() ?? 0
    if (currentTime > incomingTime) return item

    updated = true
    const existingPrice = toNumericPrice(item?.lastPrice ?? item?.price) ?? 0
    const prevPrice = nextPreviousPrices[symbol] ?? existingPrice
    const priceDirection =
      prevPrice > 0 && normalizedPayload.price !== prevPrice
        ? normalizedPayload.price > prevPrice
          ? 'up'
          : 'down'
        : null
    const priceFlash = priceDirection !== null

    nextPreviousPrices[symbol] = normalizedPayload.price

    return {
      ...item,
      symbol,
      price: normalizedPayload.price,
      lastPrice: normalizedPayload.price,
      ...(normalizedPayload.change24h !== null ? { change24h: normalizedPayload.change24h } : {}),
      ...(normalizedPayload.timestamp ? { timestamp: normalizedPayload.timestamp } : {}),
      priceDirection,
      priceFlash
    }
  })

  return {
    items: updated ? nextItems : items,
    previousPrices: nextPreviousPrices,
    updated,
    payload: updated ? normalizedPayload : null
  }
}

/** @param {Array<Record<string, unknown>>} items @returns {Array<Record<string, unknown>>} */
export function clearPriceFlashFlags(items) {
  return items.map((item) => ({
    ...item,
    priceFlash: false,
    priceDirection: null
  }))
}
