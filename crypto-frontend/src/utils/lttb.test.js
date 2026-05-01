import { describe, it, expect } from 'vitest'
import { lttbDownsample, downsampleKlines } from './lttb.js'

describe('lttbDownsample', () => {
  it('should return original data when length <= threshold', () => {
    const data = [
      { x: 1, y: 10 },
      { x: 2, y: 20 },
      { x: 3, y: 30 },
    ]
    const result = lttbDownsample(data, 5)
    expect(result).toBe(data) // 同一引用
  })

  it('should return data when threshold < 3', () => {
    const data = Array.from({ length: 100 }, (_, i) => ({ x: i, y: Math.sin(i) }))
    expect(lttbDownsample(data, 2)).toBe(data)
  })

  it('should return null/undefined for falsy input', () => {
    expect(lttbDownsample(null, 10)).toBeNull()
    expect(lttbDownsample(undefined, 10)).toBeUndefined()
  })

  it('should downsample to exactly threshold points', () => {
    const data = Array.from({ length: 200 }, (_, i) => ({ x: i, y: Math.sin(i / 10) }))
    const result = lttbDownsample(data, 50)
    expect(result).toHaveLength(50)
  })

  it('should always preserve first and last points', () => {
    const data = Array.from({ length: 100 }, (_, i) => ({ x: i, y: i * i }))
    const result = lttbDownsample(data, 10)
    expect(result[0]).toBe(data[0])
    expect(result[result.length - 1]).toBe(data[data.length - 1])
  })

  it('should preserve peaks in sinusoidal data', () => {
    // sin(x) 在 x≈π/2 (≈15.7) 处有峰值
    const data = Array.from({ length: 100 }, (_, i) => ({
      x: i,
      y: Math.sin(i / 10),
    }))
    const result = lttbDownsample(data, 20)

    // 峰值附近的点应该被保留（不要求精确索引，但结果应包含高y值点）
    const maxY = Math.max(...result.map((d) => d.y))
    expect(maxY).toBeGreaterThan(0.9)
  })

  it('should handle monotonically increasing data', () => {
    const data = Array.from({ length: 50 }, (_, i) => ({ x: i, y: i }))
    const result = lttbDownsample(data, 10)
    expect(result).toHaveLength(10)
    // 单调递增 — 输出也应大致递增
    for (let i = 1; i < result.length; i++) {
      expect(result[i].y).toBeGreaterThanOrEqual(result[i - 1].y)
    }
  })
})

describe('downsampleKlines', () => {
  const makeKlines = (n) =>
    Array.from({ length: n }, (_, i) => ({
      openTime: `2024-01-01T00:${String(i).padStart(2, '0')}:00Z`,
      open: '100',
      high: '110',
      low: '90',
      close: String(100 + Math.sin(i / 5) * 10),
      volume: '1000',
    }))

  it('should return original when length <= maxPoints', () => {
    const klines = makeKlines(50)
    expect(downsampleKlines(klines, 100)).toBe(klines)
  })

  it('should return null for null input', () => {
    expect(downsampleKlines(null)).toBeNull()
  })

  it('should downsample to maxPoints', () => {
    const klines = makeKlines(200)
    const result = downsampleKlines(klines, 30)
    expect(result).toHaveLength(30)
  })

  it('should preserve original kline objects', () => {
    const klines = makeKlines(100)
    const result = downsampleKlines(klines, 20)
    // 每个输出都应是原始对象的引用
    result.forEach((item) => {
      expect(klines).toContain(item)
    })
  })

  it('should preserve first and last kline', () => {
    const klines = makeKlines(100)
    const result = downsampleKlines(klines, 15)
    expect(result[0]).toBe(klines[0])
    expect(result[result.length - 1]).toBe(klines[klines.length - 1])
  })

  it('should support closePrice field from API DTOs', () => {
    const klines = Array.from({ length: 120 }, (_, i) => ({
      openTime: `2024-01-01T00:${String(i).padStart(2, '0')}:00Z`,
      closePrice: String(100 + Math.cos(i / 6) * 8)
    }))

    const result = downsampleKlines(klines, 24)

    expect(result).toHaveLength(24)
    expect(result[0]).toBe(klines[0])
    expect(result[result.length - 1]).toBe(klines[klines.length - 1])
  })

  it('should default maxPoints to 800', () => {
    const klines = makeKlines(1000)
    const result = downsampleKlines(klines)
    expect(result).toHaveLength(800)
  })
})
