import { afterEach, describe, expect, it, vi } from 'vitest'

import { APPEARANCE_STORAGE_KEY, applyAppearance, onAppearanceStored, saveAppearance } from '@/shared/lib/storage'

const root = document.documentElement

/** Makes the system report a light (or dark) preference for the rest of the test. */
function systemPrefers(scheme: 'light' | 'dark'): void {
  const original = window.matchMedia
  vi.spyOn(window, 'matchMedia').mockImplementation((query) => {
    const list = original(query)
    return Object.assign(list, { matches: query === '(prefers-color-scheme: dark)' && scheme === 'dark' })
  })
}

afterEach(() => {
  vi.restoreAllMocks()
})

describe('applyAppearance', () => {
  it('opens in the light theme with the default colour convention when nothing is stored, whatever the system prefers', () => {
    systemPrefers('dark')

    expect(applyAppearance()).toEqual({
      appearance: { theme: 'light', direction: 'green-up', density: 'comfortable' },
      theme: 'light',
    })
    expect(root).toHaveAttribute('data-theme', 'light')
    expect(root).not.toHaveAttribute('data-direction')
  })

  it('applies the stored theme and convention', () => {
    localStorage.setItem(
      APPEARANCE_STORAGE_KEY,
      JSON.stringify({ theme: 'light', direction: 'red-up', density: 'comfortable' }),
    )

    expect(applyAppearance()).toEqual({
      appearance: { theme: 'light', direction: 'red-up', density: 'comfortable' },
      theme: 'light',
    })
    expect(root).toHaveAttribute('data-theme', 'light')
    expect(root).toHaveAttribute('data-direction', 'red-up')
  })

  it('applies an explicit appearance without reading storage, and clears a previous convention', () => {
    root.setAttribute('data-direction', 'blue-orange')
    localStorage.setItem(
      APPEARANCE_STORAGE_KEY,
      JSON.stringify({ theme: 'light', direction: 'red-up', density: 'comfortable' }),
    )

    expect(applyAppearance({ theme: 'dark', direction: 'green-up', density: 'comfortable' }).theme).toBe('dark')
    expect(root).toHaveAttribute('data-theme', 'dark')
    expect(root).not.toHaveAttribute('data-direction')
  })

  it('marks the page compact when that density is stored, and clears the mark otherwise', () => {
    localStorage.setItem(
      APPEARANCE_STORAGE_KEY,
      JSON.stringify({ theme: 'dark', direction: 'green-up', density: 'compact' }),
    )
    expect(applyAppearance().appearance.density).toBe('compact')
    expect(root).toHaveAttribute('data-density', 'compact')

    applyAppearance({ theme: 'dark', direction: 'green-up', density: 'comfortable' })
    expect(root).not.toHaveAttribute('data-density')
  })

  it('resolves the system theme when following it [A-W7-45]', () => {
    systemPrefers('dark')
    localStorage.setItem(
      APPEARANCE_STORAGE_KEY,
      JSON.stringify({ theme: 'system', direction: 'blue-orange', density: 'comfortable' }),
    )

    expect(applyAppearance().theme).toBe('dark')
    expect(root).toHaveAttribute('data-direction', 'blue-orange')
  })

  it.each([
    ['text that is not JSON', '{theme'],
    ['a value that is not an object', '"light"'],
    ['unknown values', JSON.stringify({ theme: 'sepia', direction: 'up' })],
    ['null', 'null'],
  ])('falls back to the defaults for %s [A-W7-47→M32]', (_label, stored) => {
    localStorage.setItem(APPEARANCE_STORAGE_KEY, stored)

    expect(applyAppearance().appearance).toEqual({ theme: 'light', direction: 'green-up', density: 'comfortable' })
  })

  it('takes the theme the previous frontend stored when there is no appearance yet', () => {
    localStorage.setItem('crypto-guard-theme', 'dark')

    expect(applyAppearance().appearance).toEqual({ theme: 'dark', direction: 'green-up', density: 'comfortable' })
  })

  it('falls back to the defaults when the browser refuses to read storage', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError')
    })

    expect(applyAppearance().appearance).toEqual({ theme: 'light', direction: 'green-up', density: 'comfortable' })
  })
})

describe('saveAppearance', () => {
  it('stores the appearance where applyAppearance reads it', () => {
    expect(saveAppearance({ theme: 'dark', direction: 'red-up', density: 'comfortable' })).toBe(true)

    expect(applyAppearance().appearance).toEqual({ theme: 'dark', direction: 'red-up', density: 'comfortable' })
  })

  it('reports a browser that refuses to store', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('quota', 'QuotaExceededError')
    })

    expect(saveAppearance({ theme: 'light', direction: 'green-up', density: 'comfortable' })).toBe(false)
  })
})

const event = (key: string | null, storageArea: Storage = localStorage): StorageEvent =>
  new StorageEvent('storage', { key, storageArea })

describe('onAppearanceStored', () => {
  it('reports another tab storing an appearance or clearing storage, and nothing else', () => {
    const listener = vi.fn<() => void>()
    const stop = onAppearanceStored(listener)

    window.dispatchEvent(event(APPEARANCE_STORAGE_KEY))
    window.dispatchEvent(event(null))
    window.dispatchEvent(event('something-else'))
    window.dispatchEvent(event(APPEARANCE_STORAGE_KEY, sessionStorage))
    expect(listener).toHaveBeenCalledTimes(2)

    stop()
    window.dispatchEvent(event(APPEARANCE_STORAGE_KEY))
    expect(listener).toHaveBeenCalledTimes(2)
  })
})
