import { afterEach, describe, expect, it, vi } from 'vitest'

import { clampDockWidth, readDockWidth, saveDockWidth } from '@/shared/lib/storage'

afterEach(() => {
  localStorage.clear()
  vi.restoreAllMocks()
})

describe('the evidence dock width', () => {
  it('starts at 440 and keeps a saved width within 360–560', () => {
    expect(readDockWidth()).toBe(440)
    saveDockWidth(500.4)
    expect(readDockWidth()).toBe(500)
    saveDockWidth(9_999)
    expect(readDockWidth()).toBe(560)
    expect(clampDockWidth(10)).toBe(360)
  })

  it('falls back to the default for a stored value out of range or not a number', () => {
    localStorage.setItem('cg.dock.width', '900')
    expect(readDockWidth()).toBe(440)
    localStorage.setItem('cg.dock.width', 'wide')
    expect(readDockWidth()).toBe(440)
  })

  it('keeps working when storage refuses to be read or written', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError')
    })
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('full', 'QuotaExceededError')
    })
    expect(readDockWidth()).toBe(440)
    expect(() => {
      saveDockWidth(400)
    }).not.toThrow()
  })
})
