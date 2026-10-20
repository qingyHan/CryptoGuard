import { describe, expect, it, vi } from 'vitest'

import { readChartOverlay, saveChartOverlay } from '@/shared/lib/storage'

describe('chart overlay choices', () => {
  it('shows each overlay until the reader turns it off, for the rest of the tab session', () => {
    expect(readChartOverlay('signals')).toBe(true)
    saveChartOverlay('signals', false)
    expect(readChartOverlay('signals')).toBe(false)
    expect(readChartOverlay('levels')).toBe(true)
    saveChartOverlay('signals', true)
    expect(readChartOverlay('signals')).toBe(true)
  })

  it('shows the overlays when storage cannot be read, and does not fail when it cannot be written', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError')
    })
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('full', 'QuotaExceededError')
    })
    expect(readChartOverlay('levels')).toBe(true)
    expect(() => {
      saveChartOverlay('levels', false)
    }).not.toThrow()
  })
})
