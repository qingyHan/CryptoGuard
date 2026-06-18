import { describe, it, expect } from 'vitest'
import {
  formatPrice,
  formatVolume,
  formatChange,
  formatNumber,
  formatInteger,
  normalizeSymbol
} from './formatters'

describe('formatPrice', () => {
  it('should format a normal price', () => {
    expect(formatPrice(50000)).toBe('50,000.00')
  })

  it('should respect custom fraction digits', () => {
    expect(formatPrice(1234.5678, 4, 4)).toBe('1,234.5678')
  })

  it('should return -- for null/undefined', () => {
    expect(formatPrice(null)).toBe('--')
    expect(formatPrice(undefined)).toBe('--')
  })

  it('should return -- for NaN', () => {
    expect(formatPrice('abc')).toBe('--')
  })

  it('should handle string numbers', () => {
    expect(formatPrice('1234.50')).toBe('1,234.50')
  })

  it('should handle zero', () => {
    expect(formatPrice(0)).toBe('0.00')
  })
})

describe('formatVolume', () => {
  it('should format billions', () => {
    expect(formatVolume(1_500_000_000)).toBe('1.50B')
  })

  it('should format millions', () => {
    expect(formatVolume(2_500_000)).toBe('2.50M')
  })

  it('should format thousands', () => {
    expect(formatVolume(45_000)).toBe('45.00K')
  })

  it('should format small numbers', () => {
    expect(formatVolume(999)).toBe('999.00')
  })

  it('should return -- for null', () => {
    expect(formatVolume(null)).toBe('--')
  })
})

describe('formatChange', () => {
  it('should format positive change', () => {
    expect(formatChange(5.678)).toBe('5.68')
  })

  it('should return absolute value for negative change', () => {
    expect(formatChange(-3.14)).toBe('3.14')
  })

  it('should default to 0.00 for null', () => {
    expect(formatChange(null)).toBe('0.00')
  })

  it('should support custom digits', () => {
    expect(formatChange(1.23456, 4)).toBe('1.2346')
  })
})

describe('formatNumber', () => {
  it('should format with locale and 2 decimal places by default', () => {
    expect(formatNumber(1234567.89)).toBe('1,234,567.89')
  })

  it('should return -- for null', () => {
    expect(formatNumber(null)).toBe('--')
  })
})

describe('formatInteger', () => {
  it('should format integer with locale', () => {
    expect(formatInteger(1234567)).toBe('1,234,567')
  })

  it('should round decimal values', () => {
    expect(formatInteger(1234.7)).toBe('1,235')
  })

  it('should return 0 for null', () => {
    expect(formatInteger(null)).toBe('0')
  })
})

describe('normalizeSymbol', () => {
  it('should pass through already normalized symbols', () => {
    expect(normalizeSymbol('BTC-USDT')).toBe('BTC-USDT')
  })

  it('should normalize underscore separator', () => {
    expect(normalizeSymbol('BTC_USDT')).toBe('BTC-USDT')
  })

  it('should normalize slash separator', () => {
    expect(normalizeSymbol('ETH/USDT')).toBe('ETH-USDT')
  })

  it('should normalize lowercase concatenated', () => {
    expect(normalizeSymbol('btcusdt')).toBe('BTC-USDT')
  })

  it('should handle USDC quote', () => {
    expect(normalizeSymbol('ETHUSDC')).toBe('ETH-USDC')
  })

  it('should return empty string for falsy input', () => {
    expect(normalizeSymbol('')).toBe('')
    expect(normalizeSymbol(null)).toBe('')
    expect(normalizeSymbol(undefined)).toBe('')
  })

  it('should handle unknown symbols by returning uppercase', () => {
    expect(normalizeSymbol('UNKNOWNCOIN')).toBe('UNKNOWNCOIN')
  })
})
