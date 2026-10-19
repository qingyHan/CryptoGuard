import 'vitest-canvas-mock'
import { act, render } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { ConfluenceScene } from '@/pages/auth/ConfluenceScene'

/** Frames the scene asked for and has not cancelled; `runFrames` plays them as the browser would. */
const requested = new Map<number, FrameRequestCallback>()
let nextFrame = 1

beforeEach(() => {
  requested.clear()
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback): number => {
    const id = nextFrame
    nextFrame += 1
    requested.set(id, callback)
    return id
  })
  vi.stubGlobal('cancelAnimationFrame', (id: number): void => {
    requested.delete(id)
  })
})

function runFrames(): void {
  const due = [...requested.values()]
  requested.clear()
  act(() => {
    for (const callback of due) callback(performance.now())
  })
}

function preferReducedMotion(): void {
  vi.spyOn(window, 'matchMedia').mockImplementation((query: string): MediaQueryList =>
    Object.assign(new EventTarget(), {
      matches: query === '(prefers-reduced-motion: reduce)',
      media: query,
      onchange: null,
      addListener: () => undefined,
      removeListener: () => undefined,
    }),
  )
}

function contextOf(container: HTMLElement): CanvasRenderingContext2D {
  const context = container.querySelector('canvas')?.getContext('2d') ?? null
  if (context === null) throw new Error('The scene has no canvas.')
  return context
}

/** Counts the frames drawn on any canvas: each frame starts by clearing the scene. */
function countFrames() {
  return vi.spyOn(CanvasRenderingContext2D.prototype, 'clearRect')
}

describe('ConfluenceScene', () => {
  it('animates frame after frame while it runs', () => {
    const frames = countFrames()
    render(<ConfluenceScene paused={false} />)
    expect(requested.size).toBe(1)

    runFrames()
    runFrames()

    expect(requested.size).toBe(1)
    expect(frames).toHaveBeenCalledTimes(2)
  })

  it('stops asking for frames while paused, and carries on once resumed', () => {
    const { rerender } = render(<ConfluenceScene paused={false} />)
    runFrames()

    rerender(<ConfluenceScene paused />)
    expect(requested.size).toBe(0)

    rerender(<ConfluenceScene paused={false} />)
    expect(requested.size).toBe(1)
    runFrames()
    expect(requested.size).toBe(1)
  })

  it('asks for no frame when it starts paused', () => {
    render(<ConfluenceScene paused />)

    expect(requested.size).toBe(0)
  })

  it('draws one still frame and runs no animation when reduced motion is preferred', () => {
    preferReducedMotion()
    const frames = countFrames()
    const { rerender } = render(<ConfluenceScene paused={false} />)

    expect(requested.size).toBe(0)
    expect(frames).toHaveBeenCalledTimes(1)
    rerender(<ConfluenceScene paused />)
    rerender(<ConfluenceScene paused={false} />)
    expect(requested.size).toBe(0)
  })

  it('names the exchanges in the caption size and interface face of the design tokens', () => {
    document.documentElement.style.setProperty('--text-xs', '12px')
    document.documentElement.style.setProperty('--font-sans', 'Geist')
    const fillText = vi.spyOn(CanvasRenderingContext2D.prototype, 'fillText')
    const { container } = render(<ConfluenceScene paused={false} />)

    runFrames()

    expect(fillText.mock.calls.map(([text]) => text)).toEqual([
      'Binance',
      'OKX',
      'Bybit',
      'Coinbase',
      'Kraken',
      'Bitget',
    ])
    expect(contextOf(container).font).toBe('600 12px Geist')
    document.documentElement.style.removeProperty('--text-xs')
    document.documentElement.style.removeProperty('--font-sans')
  })

  it('cancels its frame when it goes away', () => {
    const { unmount } = render(<ConfluenceScene paused={false} />)

    unmount()

    expect(requested.size).toBe(0)
  })
})
