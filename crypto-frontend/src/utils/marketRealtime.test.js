import { describe, expect, it } from 'vitest'
import {
  clearPriceFlashFlags,
  mergeRealtimePriceUpdate,
  normalizeRealtimePricePayload
} from './marketRealtime'

describe('marketRealtime utils', () => {
  it('should normalize websocket payload with scalar price', () => {
    const payload = normalizeRealtimePricePayload({
      symbol: 'btc-usdt',
      price: '100.5',
      changePercent: '1.25',
      timestamp: '2026-04-16T10:00:00Z'
    })

    expect(payload).toEqual({
      symbol: 'BTC-USDT',
      price: 100.5,
      change24h: 1.25,
      timestamp: '2026-04-16T10:00:00Z'
    })
  })

  it('should normalize websocket payload with redis bigdecimal array shape', () => {
    const payload = normalizeRealtimePricePayload({
      symbol: 'BTC-USDT',
      price: ['java.math.BigDecimal', '123.45']
    })

    expect(payload).toEqual({
      symbol: 'BTC-USDT',
      price: 123.45,
      change24h: null,
      timestamp: null
    })
  })

  it('should merge realtime price update into the existing market item', () => {
    const result = mergeRealtimePriceUpdate(
      [
        { symbol: 'BTC-USDT', lastPrice: 100, change24h: 1.2, volume24h: 10 },
        { symbol: 'ETH-USDT', lastPrice: 200, change24h: -0.8, volume24h: 20 }
      ],
      {
        symbol: 'BTC-USDT',
        lastPrice: 101.5,
        timestamp: '2026-04-16T10:00:00Z'
      },
      { 'BTC-USDT': 100, 'ETH-USDT': 200 }
    )

    expect(result.updated).toBe(true)
    expect(result.items[0].lastPrice).toBe(101.5)
    expect(result.items[0].price).toBe(101.5)
    expect(result.items[0].priceDirection).toBe('up')
    expect(result.items[0].priceFlash).toBe(true)
    expect(result.items[1].lastPrice).toBe(200)
    expect(result.previousPrices['BTC-USDT']).toBe(101.5)
  })

  it('should ignore unknown symbols and keep list unchanged', () => {
    const items = [{ symbol: 'BTC-USDT', lastPrice: 100 }]
    const result = mergeRealtimePriceUpdate(
      items,
      { symbol: 'SOL-USDT', price: 1.5 },
      { 'BTC-USDT': 100 }
    )

    expect(result.updated).toBe(false)
    expect(result.items).toEqual(items)
  })

  it('should clear flash flags after animation window', () => {
    const items = clearPriceFlashFlags([
      { symbol: 'BTC-USDT', priceFlash: true, priceDirection: 'up' }
    ])

    expect(items).toEqual([{ symbol: 'BTC-USDT', priceFlash: false, priceDirection: null }])
  })
})
