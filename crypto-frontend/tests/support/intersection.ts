/**
 * The browser's IntersectionObserver as a test drives it: jsdom has none, so a page that reads data only
 * when a region nears the viewport would read it at once. Install this, render, then `reveal()` to say
 * that everything observed came into view. `uninstall()` restores jsdom's absence of the API.
 */
type Callback = (entries: { isIntersecting: boolean }[]) => void

export interface ViewportDriver {
  /** Reports every observed element as in view. */
  reveal: () => void
  uninstall: () => void
}

export function installViewport(): ViewportDriver {
  const watching = new Set<Callback>()
  class TestIntersectionObserver {
    private readonly callback: Callback
    constructor(callback: Callback) {
      this.callback = callback
    }
    observe(): void {
      watching.add(this.callback)
    }
    disconnect(): void {
      watching.delete(this.callback)
    }
  }
  Object.defineProperty(window, 'IntersectionObserver', {
    value: TestIntersectionObserver,
    writable: true,
    configurable: true,
  })
  return {
    reveal: () => {
      for (const callback of watching) callback([{ isIntersecting: true }])
    },
    uninstall: () => {
      Reflect.deleteProperty(window, 'IntersectionObserver')
    },
  }
}
