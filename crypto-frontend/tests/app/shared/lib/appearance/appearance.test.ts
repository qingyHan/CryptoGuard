import { act, renderHook } from '@testing-library/react'
import { createElement, type ReactNode } from 'react'
import { afterEach, describe, expect, it, vi } from 'vitest'

import {
  AppearanceProvider,
  createAppearanceController,
  useAppearance,
  useAppearanceController,
} from '@/shared/lib/appearance'
import { APPEARANCE_STORAGE_KEY } from '@/shared/lib/storage'

const root = document.documentElement

/** A system colour-scheme query whose answer the test changes, as the operating system would. */
function controllableSystem(initial: 'light' | 'dark'): { switchTo: (scheme: 'light' | 'dark') => void } {
  const query = Object.assign(new EventTarget(), {
    matches: initial === 'dark',
    media: '(prefers-color-scheme: dark)',
    onchange: null,
    addListener: () => undefined,
    removeListener: () => undefined,
  })
  vi.spyOn(window, 'matchMedia').mockImplementation(() => query)
  return {
    switchTo(scheme) {
      query.matches = scheme === 'dark'
      query.dispatchEvent(new Event('change'))
    },
  }
}

afterEach(() => {
  vi.restoreAllMocks()
})

describe('appearance controller', () => {
  it('starts from what is stored', () => {
    localStorage.setItem(
      APPEARANCE_STORAGE_KEY,
      JSON.stringify({ theme: 'light', direction: 'red-up', density: 'comfortable' }),
    )
    const controller = createAppearanceController()

    expect(controller.current()).toEqual({
      appearance: { theme: 'light', direction: 'red-up', density: 'comfortable' },
      theme: 'light',
      persisted: true,
    })
  })

  it('applies a choice at once, stores it, and tells its listeners [A-W7-46]', () => {
    const controller = createAppearanceController()
    const listener = vi.fn<() => void>()
    controller.subscribe(listener)

    controller.set({ theme: 'light', direction: 'blue-orange', density: 'comfortable' })

    expect(root).toHaveAttribute('data-theme', 'light')
    expect(root).toHaveAttribute('data-direction', 'blue-orange')
    expect(JSON.parse(localStorage.getItem(APPEARANCE_STORAGE_KEY) ?? 'null')).toEqual({
      theme: 'light',
      direction: 'blue-orange',
      density: 'comfortable',
    })
    expect(listener).toHaveBeenCalledOnce()
  })

  it('still applies a choice the browser refuses to store, and says it was not kept [A-W7-48]', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('quota', 'QuotaExceededError')
    })
    const controller = createAppearanceController()

    controller.set({ theme: 'light', direction: 'green-up', density: 'comfortable' })

    expect(root).toHaveAttribute('data-theme', 'light')
    expect(controller.current().persisted).toBe(false)
  })

  it('takes the appearance another tab stored', () => {
    const controller = createAppearanceController()
    const stopWatching = controller.watch()
    localStorage.setItem(
      APPEARANCE_STORAGE_KEY,
      JSON.stringify({ theme: 'light', direction: 'red-up', density: 'comfortable' }),
    )

    window.dispatchEvent(new StorageEvent('storage', { key: APPEARANCE_STORAGE_KEY, storageArea: localStorage }))

    expect(controller.current().appearance).toEqual({ theme: 'light', direction: 'red-up', density: 'comfortable' })
    expect(root).toHaveAttribute('data-direction', 'red-up')
    stopWatching()
  })

  it('follows the system theme while set to follow it, and ignores it otherwise [A-W7-45]', () => {
    const system = controllableSystem('dark')
    localStorage.setItem(
      APPEARANCE_STORAGE_KEY,
      JSON.stringify({ theme: 'system', direction: 'green-up', density: 'comfortable' }),
    )
    const controller = createAppearanceController()
    const stopWatching = controller.watch()
    expect(controller.current().theme).toBe('dark')

    system.switchTo('light')
    expect(controller.current().theme).toBe('light')
    expect(root).toHaveAttribute('data-theme', 'light')

    controller.set({ theme: 'dark', direction: 'green-up', density: 'comfortable' })
    system.switchTo('light')
    expect(root).toHaveAttribute('data-theme', 'dark')
    stopWatching()
  })

  it('tells a listener nothing after it unsubscribes', () => {
    const controller = createAppearanceController()
    const listener = vi.fn<() => void>()
    controller.subscribe(listener)()

    controller.set({ theme: 'light', direction: 'green-up', density: 'comfortable' })

    expect(listener).not.toHaveBeenCalled()
  })

  it('follows nothing outside watching, and follows again when watched again, as an effect run twice does', () => {
    const system = controllableSystem('dark')
    localStorage.setItem(
      APPEARANCE_STORAGE_KEY,
      JSON.stringify({ theme: 'system', direction: 'green-up', density: 'comfortable' }),
    )
    const controller = createAppearanceController()
    const listener = vi.fn<() => void>()
    controller.subscribe(listener)

    system.switchTo('light')
    expect(listener).not.toHaveBeenCalled()

    controller.watch()()
    system.switchTo('dark')
    window.dispatchEvent(new StorageEvent('storage', { key: APPEARANCE_STORAGE_KEY, storageArea: localStorage }))
    expect(listener).not.toHaveBeenCalled()

    const stopWatching = controller.watch()
    system.switchTo('light')
    expect(listener).toHaveBeenCalledOnce()
    expect(controller.current().theme).toBe('light')
    stopWatching()
  })
})

describe('useAppearance', () => {
  it('re-renders with each new appearance', () => {
    const controller = createAppearanceController()
    const { result } = renderHook(() => useAppearance(controller))

    act(() => {
      controller.set({ theme: 'light', direction: 'red-up', density: 'comfortable' })
    })

    expect(result.current.appearance).toEqual({ theme: 'light', direction: 'red-up', density: 'comfortable' })
  })
})

describe('useAppearanceController', () => {
  it('returns the controller the workspace provides', () => {
    const controller = createAppearanceController()
    const wrapper = ({ children }: { children: ReactNode }): ReactNode =>
      createElement(AppearanceProvider, { value: controller }, children)
    const { result } = renderHook(() => useAppearanceController(), { wrapper })

    expect(result.current).toBe(controller)
  })

  it('names the missing provider when used outside one', () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
    expect(() => renderHook(() => useAppearanceController())).toThrow(/needs an AppearanceProvider/)
  })
})
