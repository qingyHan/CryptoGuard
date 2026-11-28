import 'vitest-canvas-mock'
import '@testing-library/jest-dom/vitest'
import { cleanup, configure } from '@testing-library/react'
import { afterAll, afterEach, beforeAll } from 'vitest'

import { server, unhandledRequests } from './msw/server'

// How long a findBy… or waitFor waits for the page to get there. A full run with coverage keeps every
// core busy, and lazily loaded parts can then take longer than the library's default second; what is
// asserted does not change.
configure({ asyncUtilTimeout: 3_000 })

beforeAll(() => server.listen({ onUnhandledFrame: 'error' }))
afterEach(() => {
  cleanup()
  // Appearance is stored per browser and applied to <html>, chart overlays per tab; each test starts
  // from a fresh browser.
  localStorage.clear()
  sessionStorage.clear()
  document.documentElement.removeAttribute('data-theme')
  document.documentElement.removeAttribute('data-direction')
  document.documentElement.removeAttribute('data-density')
  server.resetHandlers()
  unhandledRequests.assertNoneSince()
})
afterAll(() => server.close())

// jsdom does not implement scrolling; the router's scroll restoration calls it on navigation.
Object.defineProperty(window, 'scrollTo', { value: () => undefined, writable: true })

// jsdom has no layout: it lacks ResizeObserver and scrollIntoView, which the command palette (cmdk)
// and Base UI's popups call. Observing nothing and scrolling nowhere is what a layout-less page would do.
class NoLayoutResizeObserver {
  observe(): void {}
  unobserve(): void {}
  disconnect(): void {}
}
Object.defineProperty(window, 'ResizeObserver', { value: NoLayoutResizeObserver, writable: true })
Object.defineProperty(Element.prototype, 'scrollIntoView', { value: () => undefined, writable: true })

// jsdom has no media queries either; the page behaves as on a system set to the dark theme.
Object.defineProperty(window, 'matchMedia', {
  writable: true,
  value: (query: string): MediaQueryList => {
    const list: MediaQueryList = Object.assign(new EventTarget(), {
      matches: query === '(prefers-color-scheme: dark)',
      media: query,
      onchange: null,
      addListener: () => undefined,
      removeListener: () => undefined,
    })
    return list
  },
})

// jsdom lacks reportError; in browsers it dispatches the window's error event, as this does.
Object.defineProperty(window, 'reportError', {
  writable: true,
  value: (error: unknown): void => {
    window.dispatchEvent(new ErrorEvent('error', { error, message: String(error) }))
  },
})
