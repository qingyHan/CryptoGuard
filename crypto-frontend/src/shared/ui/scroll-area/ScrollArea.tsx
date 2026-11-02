import { useLayoutEffect, useState, type ReactNode } from 'react'

import { cn } from '@/shared/lib/cn'

export interface ScrollAreaProps {
  /** Names the area for assistive technology once it scrolls: 「错误详情」. */
  label: string
  /** The area's size and overflow, e.g. `max-h-40 overflow-auto`. */
  className?: string
  /** Preformatted text keeps its spaces and line breaks. */
  preformatted?: boolean
  children: ReactNode
}

/** Whether an element scrolls now, either way; watched as it or its content changes size. */
function useScrolls(): [(element: HTMLElement | null) => void, boolean] {
  const [element, setElement] = useState<HTMLElement | null>(null)
  const [scrolls, setScrolls] = useState(false)
  useLayoutEffect(() => {
    if (element === null) return undefined
    const check = (): void => {
      setScrolls(element.scrollWidth > element.clientWidth || element.scrollHeight > element.clientHeight)
    }
    check()
    const observer = new ResizeObserver(check)
    observer.observe(element)
    if (element.firstElementChild !== null) observer.observe(element.firstElementChild)
    return () => {
      observer.disconnect()
    }
  }, [element])
  return [setElement, scrolls]
}

/**
 * A box whose content may be larger than it. While the content overflows, the box is a named region
 * that takes focus, so the keyboard can scroll it (WCAG 2.1.1); while it fits, it is plain and not a tab
 * stop. Use it for any `overflow-auto` box that holds no focusable content of its own.
 */
export function ScrollArea({ label, className, preformatted = false, children }: ScrollAreaProps): React.JSX.Element {
  const [ref, scrolls] = useScrolls()
  // Focusable only while it scrolls, as the shared Table does when it scrolls sideways.
  const reachable = scrolls ? { tabIndex: 0, role: 'region', 'aria-label': label } : {}
  const look = cn('focus-visible:outline-2 focus-visible:outline-brand', className)
  return preformatted ? (
    <pre ref={ref} className={look} {...reachable}>
      {children}
    </pre>
  ) : (
    <div ref={ref} className={look} {...reachable}>
      {children}
    </div>
  )
}
