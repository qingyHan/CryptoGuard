import 'vitest-canvas-mock'
import { describe, expect, it, vi } from 'vitest'

import { createMarketCanvas, sceneLayout } from '@/pages/auth/market-scene-canvas'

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

/** A scene on a 1200 × 800 canvas, with nothing but the grid and the ring to draw. */
function openCanvas() {
  const element = document.createElement('canvas')
  const context = element.getContext('2d')
  if (context === null) throw new Error('No 2D context.')
  const scene = createMarketCanvas(element, context)
  const layout = sceneLayout(1200, 800, 0)
  scene.setLayout(layout)
  return { scene, context, layout }
}

/** How many circles of at least `radius` a frame strokes: the ring's and any ping leaving the coin. */
function circlesAtLeast(context: CanvasRenderingContext2D, radius: number, draw: () => void): number {
  // The mock context's methods are mocks already: clear what earlier frames recorded.
  const arcs = vi.spyOn(context, 'arc')
  arcs.mockClear()
  draw()
  const count = arcs.mock.calls.filter(([, , r]) => r >= radius).length
  arcs.mockRestore()
  return count
}

describe('market scene canvas · price ripples', () => {
  it('sends a ping from the coin when the same coin’s price changes, not on the first price or a new coin', () => {
    const { scene, context, layout } = openCanvas()
    const now = performance.now()
    const beyondRing = layout.ring * 1.01
    const atRest = circlesAtLeast(context, beyondRing, () => {
      scene.frame(now)
    })

    scene.setPrice('BTC-USDT', 100)
    scene.setPrice('ETH-USDT', 50)
    expect(
      circlesAtLeast(context, beyondRing, () => {
        scene.frame(now + 10)
      }),
    ).toBe(atRest)

    scene.setPrice('ETH-USDT', 51)
    expect(
      circlesAtLeast(context, beyondRing, () => {
        scene.frame(performance.now() + 100)
      }),
    ).toBe(atRest + 1)
  })

  it('lets a ripple fade out', () => {
    const { scene, context, layout } = openCanvas()
    scene.setPrice('BTC-USDT', 100)
    scene.setPrice('BTC-USDT', 99)
    const beyondRing = layout.ring * 1.01
    const atRest = circlesAtLeast(context, beyondRing, () => {
      scene.frame(performance.now() + 5_000)
    })

    expect(
      circlesAtLeast(context, beyondRing, () => {
        scene.frame(performance.now() + 5_100)
      }),
    ).toBe(atRest)
  })

  it('sends no ripple under reduced motion', () => {
    preferReducedMotion()
    const { scene, context, layout } = openCanvas()
    const beyondRing = layout.ring * 1.01
    const atRest = circlesAtLeast(context, beyondRing, () => {
      scene.frame(performance.now())
    })

    scene.setPrice('BTC-USDT', 100)
    scene.setPrice('BTC-USDT', 101)

    expect(
      circlesAtLeast(context, beyondRing, () => {
        scene.frame(performance.now() + 100)
      }),
    ).toBe(atRest)
  })
})

/** The sizes of the grid's dots drawn in one frame. */
function dotSizes(context: CanvasRenderingContext2D, draw: () => void): number[] {
  const rects = vi.spyOn(context, 'fillRect')
  rects.mockClear()
  draw()
  const sizes = rects.mock.calls.map(([, , width]) => width)
  rects.mockRestore()
  return sizes
}

describe('market scene canvas · pointer', () => {
  it('lights and enlarges the dots near the pointer, and leaves them at rest once it has gone', () => {
    const { scene, context } = openCanvas()
    expect(
      new Set(
        dotSizes(context, () => {
          scene.frame(performance.now())
        }),
      ),
    ).toEqual(new Set([2]))

    scene.setPointer({ x: 300, y: 300 })
    const near = dotSizes(context, () => {
      scene.frame(performance.now() + 16)
    })
    expect(Math.max(...near)).toBeGreaterThan(3)
    expect(near.filter((size) => size > 2).length).toBeLessThan(near.length / 10)

    scene.setPointer(undefined)
    expect(
      new Set(
        dotSizes(context, () => {
          scene.frame(performance.now() + 32)
        }),
      ),
    ).toEqual(new Set([2]))
  })

  it('draws a still frame on the next animation frame when the pointer moves under reduced motion, once however often it moves', () => {
    preferReducedMotion()
    const frames: FrameRequestCallback[] = []
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation((callback) => {
      frames.push(callback)
      return frames.length
    })
    const { scene, context } = openCanvas()
    const rects = vi.spyOn(context, 'fillRect')
    rects.mockClear()

    scene.setPointer({ x: 300, y: 300 })
    scene.setPointer({ x: 310, y: 300 })
    scene.setPointer({ x: 320, y: 300 })
    expect(rects).not.toHaveBeenCalled()
    expect(frames).toHaveLength(1)

    frames[0]?.(performance.now())
    expect(Math.max(...rects.mock.calls.map(([, , width]) => width))).toBeGreaterThan(3)
  })
})
