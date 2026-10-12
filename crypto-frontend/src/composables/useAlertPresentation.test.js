import { describe, expect, it } from 'vitest'
import { useAlertPresentation } from './useAlertPresentation'

describe('alert tag presentation', () => {
  const presentation = useAlertPresentation()
  const validTypes = ['primary', 'success', 'info', 'warning', 'danger']

  it('keeps missing prices and composite provenance explicit', () => {
    expect(presentation.formatPrice(null)).toBe('未提供')
    expect(presentation.formatPrice('invalid')).toBe('未提供')
    expect(presentation.formatPrice(0)).toBe('0.00')
    expect(presentation.getSourceName('composite')).toBe('跨交易所复合市场')
    expect(presentation.getSourceName(null)).toBe('来源未知')
    expect(presentation.getAlertTypeName('FUNDING_RATE_ANOMALY')).toBe('资金费率异常')
  })

  it.each([
    'PRICE_SPIKE',
    'PRICE_DROP',
    'VOLUME_ANOMALY',
    'WHALE_TRADE',
    'ARBITRAGE_OPPORTUNITY',
    'UNKNOWN',
    null,
    undefined
  ])('uses a supported tag type for %s', (type) => {
    expect(validTypes).toContain(presentation.getAlertTypeTag(type))
  })

  it('uses a neutral fallback for unknown severity without hiding its label', () => {
    expect(presentation.getSeverityType('NEW_SEVERITY')).toBe('info')
    expect(presentation.getSeverityName('NEW_SEVERITY')).toBe('NEW_SEVERITY')
    expect(presentation.getAlertTypeTag('ARBITRAGE_OPPORTUNITY')).toBe('primary')
  })
})
