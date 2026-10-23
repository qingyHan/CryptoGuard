import { describe, expect, it } from 'vitest'

import { confidenceText, durationText, exchangeCountText, netTone, pctText, priceText } from '@/pages/arbitrage/format'

describe('arbitrage figures', () => {
  it('writes an unknown percentage or price as 「—」 and keeps a real 0 [E-A7-11]', () => {
    expect(pctText(undefined)).toBe('—')
    expect(pctText(0)).toBe('0.00%')
    expect(pctText(-0.05)).toBe('−0.05%')
    expect(priceText(undefined)).toBe('—')
    expect(priceText(0)).toBe('$0.00')
    expect(priceText(0.5487125)).toBe('$0.548713')
    expect(priceText(67480.1)).toBe('$67,480.10')
  })

  it('writes durations, exchange counts and confidence, saying unknown as such', () => {
    expect(durationText(undefined)).toBe('未知')
    expect(durationText(900)).toBe('900ms')
    expect(durationText(4200)).toBe('4.2s')
    expect(durationText(12_500)).toBe('13s')
    expect(exchangeCountText(undefined)).toBe('未知')
    expect(exchangeCountText(3)).toBe('3 所')
    expect(confidenceText(undefined)).toBe('—')
    expect(confidenceText(0.774)).toBe('77%')
  })

  it('reads a net spread above 0.3% as worth acting on, up to it as thin, and 0 or less as nothing', () => {
    expect(netTone(0.31)).toContain('text-up-fg')
    expect(netTone(0.3)).toContain('text-warning-fg')
    expect(netTone(0.01)).toContain('text-warning-fg')
    expect(netTone(0)).toBe('text-text-3')
    expect(netTone(undefined)).toBe('text-text-2')
  })
})
