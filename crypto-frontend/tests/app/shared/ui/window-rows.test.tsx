import { act, renderHook } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'

import { useWindowRows } from '@/shared/ui/data-table/use-window-rows'

/** A ResizeObserver the test reports sizes through, in place of the layout the test DOM lacks. */
let report: ResizeObserverCallback = () => undefined
class ReportingObserver {
  constructor(callback: ResizeObserverCallback) {
    report = callback
  }
  observe(): void {}
  unobserve(): void {}
  disconnect(): void {}
}

/** A drawn row with this key that measures `height`. */
function row(key: string | undefined, height: number, kind: 'html' | 'svg' = 'html'): ResizeObserverEntry {
  const element =
    kind === 'html' ? document.createElement('tr') : document.createElementNS('http://www.w3.org/2000/svg', 'g')
  if (key !== undefined) element.setAttribute('data-key', key)
  element.getBoundingClientRect = () => DOMRect.fromRect({ width: 100, height })
  return {
    target: element,
    contentRect: DOMRect.fromRect({ width: 100, height }),
    borderBoxSize: [],
    contentBoxSize: [],
    devicePixelContentBoxSize: [],
  }
}

const layoutless = window.ResizeObserver
afterEach(() => {
  window.ResizeObserver = layoutless
})

const KEYS = Array.from({ length: 1000 }, (_, index) => `r${String(index)}`)

describe('useWindowRows, measuring the drawn rows', () => {
  it('counts a row at its measured height, keeps the estimate for a row measured at it, and ignores what it cannot place', () => {
    window.ResizeObserver = ReportingObserver
    const { result } = renderHook(() => useWindowRows({ keys: KEYS, estimate: 36, overscan: 0 }))
    const height = (): number => result.current[0].before + result.current[0].after
    const total = 36 * 1000
    expect(height()).toBe(total - 36 * (result.current[0].end - result.current[0].start))
    const first = result.current[0]

    // At the estimate, a row with no key, a row of no height, an element with no dataset: no change.
    act(() => {
      report(
        [row('r999', 36), row(undefined, 80), row('r998', 0), row('r997', 80, 'svg')],
        new ReportingObserver(report),
      )
    })
    expect(result.current[0]).toBe(first)

    // A row below the window measured taller: the space after the drawn rows grows by the difference.
    act(() => {
      report([row('r999', 100)], new ReportingObserver(report))
    })
    expect(result.current[0].after).toBe(first.after + 64)
  })

  it('asks nothing of an element that is gone', () => {
    const { result } = renderHook(() => useWindowRows({ keys: KEYS, estimate: 36, overscan: 0 }))
    expect(result.current[1].measure(null)).toBeUndefined()
  })
})
