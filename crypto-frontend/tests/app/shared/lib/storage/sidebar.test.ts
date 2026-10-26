import { afterEach, describe, expect, it, vi } from 'vitest'

import { clampSidebarWidth, readSidebar, saveSidebar } from '@/shared/lib/storage'

afterEach(() => {
  localStorage.clear()
  vi.restoreAllMocks()
})

describe('the sidebar preference', () => {
  it('leaves the fold to the screen and opens at 240 until the reader chooses', () => {
    expect(readSidebar()).toEqual({ folded: undefined, width: 240 })
  })

  it('keeps a choice, holding the width to 208–320', () => {
    saveSidebar({ folded: true, width: 400.6 })
    expect(readSidebar()).toEqual({ folded: true, width: 320 })
    saveSidebar({ folded: false, width: 250.4 })
    expect(readSidebar()).toEqual({ folded: false, width: 250 })
    expect(clampSidebarWidth(10)).toBe(208)
  })

  it('reads each part on its own, falling back for whatever is missing, out of range or of the wrong kind', () => {
    localStorage.setItem('cg.sidebar', JSON.stringify({ folded: 'yes', width: 260 }))
    expect(readSidebar()).toEqual({ folded: undefined, width: 260 })
    localStorage.setItem('cg.sidebar', JSON.stringify({ folded: true, width: 900 }))
    expect(readSidebar()).toEqual({ folded: true, width: 240 })
    localStorage.setItem('cg.sidebar', JSON.stringify({ folded: false, width: 100 }))
    expect(readSidebar()).toEqual({ folded: false, width: 240 })
    localStorage.setItem('cg.sidebar', JSON.stringify({ width: '260' }))
    expect(readSidebar()).toEqual({ folded: undefined, width: 240 })
    localStorage.setItem('cg.sidebar', JSON.stringify({}))
    expect(readSidebar()).toEqual({ folded: undefined, width: 240 })
  })

  it('falls back to the defaults for something that is not a preference at all', () => {
    for (const stored of ['42', '"open"', 'not json']) {
      localStorage.setItem('cg.sidebar', stored)
      expect(readSidebar()).toEqual({ folded: undefined, width: 240 })
    }
  })

  it('keeps working when storage refuses to be read or written', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError')
    })
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('full', 'QuotaExceededError')
    })
    expect(() => {
      saveSidebar({ folded: true, width: 240 })
    }).not.toThrow()
    expect(readSidebar()).toEqual({ folded: undefined, width: 240 })
  })
})
