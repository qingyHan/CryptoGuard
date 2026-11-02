import { useCallback, useState, useSyncExternalStore } from 'react'

/** Whether `query` matches now, following its changes (window resize, zoom, system settings). */
export function useMediaQuery(query: string): boolean {
  return useSyncExternalStore(
    (onChange) => {
      const list = matchMedia(query)
      list.addEventListener('change', onChange)
      return () => {
        list.removeEventListener('change', onChange)
      }
    },
    () => matchMedia(query).matches,
  )
}

/**
 * Whether the element has come within a screen of the viewport; once it has, it stays seen. Panels
 * below the fold use it to read their data only when the reader gets near them. Where the browser
 * cannot tell (no IntersectionObserver), everything counts as seen.
 */
export function useSeen(): readonly [watch: (element: Element | null) => void, seen: boolean] {
  const [seen, setSeen] = useState(() => typeof IntersectionObserver === 'undefined')
  // A ref callback: a new function on each render would make React detach and attach it again, and the
  // observer would be thrown away and remade every time.
  const watch = useCallback((element: Element | null) => {
    if (element === null || typeof IntersectionObserver === 'undefined') return undefined
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries.some((entry) => entry.isIntersecting)) {
          setSeen(true)
          observer.disconnect()
        }
      },
      { rootMargin: '100% 0px' },
    )
    observer.observe(element)
    return () => {
      observer.disconnect()
    }
  }, [])
  return [watch, seen] as const
}
