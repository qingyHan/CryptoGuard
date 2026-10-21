import { act, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'

import { useSeen } from '@/shared/lib/media'

function Probe(): React.JSX.Element {
  const [watch, seen] = useSeen()
  return <p ref={watch}>{seen ? 'seen' : 'not yet'}</p>
}

type Report = (entries: { isIntersecting: boolean }[]) => void

/** A browser's IntersectionObserver as a test drives it: the test reports what came into view. */
function observers(): { report: (visible: boolean) => void; disconnected: () => number } {
  const callbacks: Report[] = []
  let disconnects = 0
  class TestObserver {
    constructor(callback: Report) {
      callbacks.push(callback)
    }
    observe(): void {}
    disconnect(): void {
      disconnects += 1
    }
  }
  Object.defineProperty(window, 'IntersectionObserver', { value: TestObserver, writable: true, configurable: true })
  return {
    report: (visible) => {
      for (const callback of callbacks) callback([{ isIntersecting: visible }])
    },
    disconnected: () => disconnects,
  }
}

afterEach(() => {
  Reflect.deleteProperty(window, 'IntersectionObserver')
})

describe('useSeen', () => {
  it('counts everything as seen where the browser cannot tell', () => {
    render(<Probe />)
    expect(screen.getByText('seen')).toBeInTheDocument()
  })

  it('stays unseen until the element nears the viewport, then stays seen and stops watching', () => {
    const io = observers()
    render(<Probe />)
    expect(screen.getByText('not yet')).toBeInTheDocument()
    act(() => {
      io.report(false)
    })
    expect(screen.getByText('not yet')).toBeInTheDocument()
    act(() => {
      io.report(true)
    })
    expect(screen.getByText('seen')).toBeInTheDocument()
    expect(io.disconnected()).toBeGreaterThan(0)
  })
})
