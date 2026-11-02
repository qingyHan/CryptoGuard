import { describe, expect, it, vi } from 'vitest'

import { sessionMarkerStore } from '@/shared/lib/storage'

describe('sessionMarkerStore', () => {
  it('keeps the marker under cg.session-change', () => {
    const store = sessionMarkerStore()

    expect(store?.read()).toBeNull()
    store?.write('signed-in:0123')

    expect(localStorage.getItem('cg.session-change')).toBe('signed-in:0123')
    expect(store?.read()).toBe('signed-in:0123')
  })

  it('reads nothing when storage cannot be read', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError')
    })

    expect(sessionMarkerStore()?.read()).toBeNull()
  })

  it('carries on when storage refuses the write', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('quota', 'QuotaExceededError')
    })

    expect(() => sessionMarkerStore()?.write('signed-out:0123')).not.toThrow()
  })

  it('offers no store where the browser has no localStorage', () => {
    vi.stubGlobal('localStorage', undefined)
    const store = sessionMarkerStore()
    // The shared clean-up clears localStorage before stubs are undone, so put it back here.
    vi.unstubAllGlobals()

    expect(store).toBeNull()
  })
})
