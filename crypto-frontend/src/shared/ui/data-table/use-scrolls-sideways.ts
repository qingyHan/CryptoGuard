import { useLayoutEffect, useState } from 'react'

/**
 * Whether an element scrolls sideways now: its content is wider than it is. Watched as either side
 * changes size (the window, a sidebar, the content). Give the returned ref to the scrolling element.
 */
export function useScrollsSideways(): [(element: HTMLElement | null) => void, boolean] {
  const [element, setElement] = useState<HTMLElement | null>(null)
  const [sideways, setSideways] = useState(false)
  useLayoutEffect(() => {
    if (element === null) return undefined
    const check = (): void => {
      setSideways(element.scrollWidth > element.clientWidth)
    }
    check()
    const observer = new ResizeObserver(check)
    observer.observe(element)
    if (element.firstElementChild !== null) observer.observe(element.firstElementChild)
    return () => {
      observer.disconnect()
    }
  }, [element])
  return [setElement, sideways]
}
