import { describe, expect, it } from 'vitest'

import { directionOf, formatNumber, formatSigned } from '@/shared/lib/format'

describe('formatNumber', () => {
  it('groups thousands and fixes the decimals [A-R7-31]', () => {
    expect(formatNumber(67412.5)).toBe('67,412.50')
    expect(formatNumber(2184, 0)).toBe('2,184')
    expect(formatNumber(0.53214, 4)).toBe('0.5321')
  })

  it('writes negatives with a real minus sign, and never a negative zero', () => {
    expect(formatNumber(-1.32)).toBe('−1.32')
    expect(formatNumber(-0.001)).toBe('0.00')
    expect(formatNumber(0)).toBe('0.00')
  })
})

describe('formatSigned', () => {
  it('signs every change that survives rounding', () => {
    expect(formatSigned(0.82)).toBe('+0.82')
    expect(formatSigned(-0.41)).toBe('−0.41')
    expect(formatSigned(0.001)).toBe('0.00')
    expect(formatSigned(0)).toBe('0.00')
    expect(formatSigned(1234.5, 1)).toBe('+1,234.5')
  })
})

describe('directionOf', () => {
  it('reads the direction after rounding, so a change too small to show is flat', () => {
    expect(directionOf(0.82)).toBe('up')
    expect(directionOf(-0.41)).toBe('down')
    expect(directionOf(0.004)).toBe('flat')
    expect(directionOf(-0.004)).toBe('flat')
    expect(directionOf(0.004, 3)).toBe('up')
    expect(directionOf(0)).toBe('flat')
  })
})
