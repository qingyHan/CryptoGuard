import 'vitest-canvas-mock'
import { QueryClientProvider } from '@tanstack/react-query'
import { act, fireEvent, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http } from 'msw'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { createPlatform } from '@/app/platform'
import { createQueryClient } from '@/app/query-client'
import { MarketScene } from '@/pages/auth/MarketScene'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'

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

function renderScene(paused = false) {
  const queryClient = createQueryClient()
  const platform = createPlatform(queryClient, { channel: null, locks: null })
  const view = (next: boolean): React.JSX.Element => (
    <QueryClientProvider client={queryClient}>
      <MarketScene platform={platform} paused={next} />
    </QueryClientProvider>
  )
  const rendered = render(view(paused))
  return {
    ...rendered,
    setPaused: (next: boolean) => {
      rendered.rerender(view(next))
    },
  }
}

/** The fused price reading, apart from the prices on the coin rail. */
const readingOf = (market: HTMLElement): HTMLElement => within(market).getByRole('region', { name: '融合价' })

async function marketShown(): Promise<HTMLElement> {
  const market = screen.getByRole('region', { name: '实时行情' })
  await within(readingOf(market)).findByText('67,412.50')
  return market
}

describe('MarketScene · what it shows', () => {
  it('shows the fused BTC price, its 24-hour change and how each exchange stands behind it', async () => {
    renderScene()
    const market = await marketShown()

    expect(within(market).getByText('Bitcoin')).toBeInTheDocument()
    expect(within(readingOf(market)).getByText('+0.82%')).toBeInTheDocument()
    expect(within(market).getByText('2 个交易所参与融合，1 个已隔离')).toBeInTheDocument()

    const exchanges = within(within(market).getByRole('list', { name: '交易所' })).getAllByRole('listitem')
    expect(exchanges.map((item) => item.textContent)).toEqual([
      'Binance采纳67,418.20+0.8 bp',
      'OKX降权 0.6267,409.80−0.4 bp',
      'Bybit已隔离—无报价',
    ])
  })

  it('names only the exchanges the backend reports, never a fixed list', async () => {
    server.use(http.get('/api/market/price', () => respondWith('market/price.eth')))
    renderScene()
    const market = screen.getByRole('region', { name: '实时行情' })

    expect(await within(readingOf(market)).findByText('3,486.72')).toBeInTheDocument()
    const names = within(within(market).getByRole('list', { name: '交易所' }))
      .getAllByRole('listitem')
      .map((item) => item.textContent.slice(0, item.textContent.search(/采纳|降权|已隔离/)))
    expect(names).toEqual(['Binance', 'OKX', 'Bybit'])
    expect(within(market).getByText('3 个交易所参与融合')).toBeInTheDocument()
  })

  it('says the market is unavailable rather than showing a price it does not have', async () => {
    const user = userEvent.setup()
    renderScene()
    const market = await marketShown()

    await user.click(within(market).getByRole('button', { name: /^SOL/ }))

    expect(await within(market).findByText('行情暂不可用')).toBeInTheDocument()
    expect(within(market).getByText('Solana')).toBeInTheDocument()
    expect(within(market).queryByRole('list', { name: '交易所' })?.children ?? []).toHaveLength(0)
  })

  it('switches coin from the rail, marking the one shown', async () => {
    const user = userEvent.setup()
    renderScene()
    const market = await marketShown()
    const rail = within(market).getByRole('group', { name: '选择币种' })
    expect(within(rail).getByRole('button', { name: /^BTC/ })).toHaveAttribute('aria-pressed', 'true')

    await user.click(within(rail).getByRole('button', { name: /^ETH/ }))

    expect(within(rail).getByRole('button', { name: /^ETH/ })).toHaveAttribute('aria-pressed', 'true')
    expect(within(rail).getByRole('button', { name: /^BTC/ })).toHaveAttribute('aria-pressed', 'false')
    expect(await within(market).findByText('Ethereum')).toBeInTheDocument()
    expect(within(readingOf(market)).getByText('3,486.72')).toBeInTheDocument()
  })
})

describe('MarketScene · rotation', () => {
  it('moves to the next coin on its own, and stops once someone picks one', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    const user = userEvent.setup()
    renderScene()
    const market = await marketShown()
    const rail = within(market).getByRole('group', { name: '选择币种' })

    act(() => {
      vi.advanceTimersByTime(9_000)
    })
    expect(within(rail).getByRole('button', { name: /^ETH/ })).toHaveAttribute('aria-pressed', 'true')

    await user.click(within(rail).getByRole('button', { name: /^BTC/ }))
    act(() => {
      vi.advanceTimersByTime(27_000)
    })
    expect(within(rail).getByRole('button', { name: /^BTC/ })).toHaveAttribute('aria-pressed', 'true')
    vi.useRealTimers()
  })

  it('holds the coin while paused', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    renderScene(true)
    const market = await marketShown()

    act(() => {
      vi.advanceTimersByTime(27_000)
    })

    const rail = within(market).getByRole('group', { name: '选择币种' })
    expect(within(rail).getByRole('button', { name: /^BTC/ })).toHaveAttribute('aria-pressed', 'true')
    vi.useRealTimers()
  })
})

describe('MarketScene · animation', () => {
  it('animates frame after frame, stops asking for frames while paused and carries on once resumed', async () => {
    const clears = vi.spyOn(CanvasRenderingContext2D.prototype, 'clearRect')
    const { setPaused } = renderScene()
    await marketShown()
    expect(requested.size).toBe(1)
    runFrames()
    runFrames()
    expect(clears.mock.calls.length).toBeGreaterThanOrEqual(2)

    setPaused(true)
    expect(requested.size).toBe(0)

    setPaused(false)
    expect(requested.size).toBe(1)
  })

  it('asks for no frame when it starts paused, and cancels its frame when it goes away', async () => {
    renderScene(true)
    await marketShown()
    expect(requested.size).toBe(0)

    const { unmount } = renderScene()
    expect(requested.size).toBe(1)
    unmount()
    expect(requested.size).toBe(0)
  })

  it('stops animating when the reader turns motion off while the page is open, and starts again when it is back on', async () => {
    let reduce = false
    const lists: EventTarget[] = []
    vi.spyOn(window, 'matchMedia').mockImplementation((query: string): MediaQueryList => {
      const list = Object.assign(new EventTarget(), {
        get matches() {
          return query === '(prefers-reduced-motion: reduce)' ? reduce : false
        },
        media: query,
        onchange: null,
        addListener: () => undefined,
        removeListener: () => undefined,
      })
      lists.push(list)
      return list
    })
    renderScene()
    await marketShown()
    await vi.waitFor(() => {
      expect(requested.size).toBeGreaterThan(0)
    })

    reduce = true
    act(() => {
      for (const list of lists) list.dispatchEvent(new Event('change'))
    })
    expect(requested.size).toBe(0)

    reduce = false
    act(() => {
      for (const list of lists) list.dispatchEvent(new Event('change'))
    })
    expect(requested.size).toBeGreaterThan(0)
  })

  it('runs no animation under reduced motion, drawing a still frame when the data changes', async () => {
    preferReducedMotion()
    const fills = vi.spyOn(CanvasRenderingContext2D.prototype, 'fillRect')
    renderScene()
    await marketShown()
    await vi.waitFor(() => {
      expect(fills).toHaveBeenCalled()
    })

    expect(requested.size).toBe(0)
  })
})

describe('MarketScene · candles', () => {
  it('lays the candles on a two-hour axis, the newest at the right edge, however few there are', async () => {
    preferReducedMotion()
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue(
      DOMRect.fromRect({ width: 1200, height: 800 }),
    )
    const bodies = vi.spyOn(CanvasRenderingContext2D.prototype, 'fillRect')
    renderScene()
    await marketShown()

    // The sample holds sixty consecutive minutes: they fill the right half of the 120-minute axis.
    await vi.waitFor(() => {
      expect(bodies.mock.calls.length).toBeGreaterThanOrEqual(60)
    })
    const last = bodies.mock.calls.slice(-60)
    const slot = 1200 / 120
    for (const [, , width] of last) expect(width).toBeCloseTo(slot * 0.64)
    const lefts = last.map(([x]) => x)
    expect(Math.max(...lefts)).toBeCloseTo(1200 - slot / 2 - slot * 0.32)
    expect(Math.min(...lefts)).toBeCloseTo(1200 - slot / 2 - 59 * slot - slot * 0.32)
  })
})

describe('MarketScene · pointer', () => {
  it('tilts the coin towards the pointer and levels it again once the pointer leaves', async () => {
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue(
      DOMRect.fromRect({ width: 1200, height: 800 }),
    )
    renderScene()
    const market = await marketShown()

    // Up and to the right of the coin (the instrument sits at 56 % across, half way down).
    fireEvent.pointerMove(market, { clientX: 1100, clientY: 100 })
    const tiltX = Number.parseFloat(market.style.getPropertyValue('--tilt-x'))
    const tiltY = Number.parseFloat(market.style.getPropertyValue('--tilt-y'))
    expect(tiltX).toBeGreaterThan(0)
    expect(tiltY).toBeGreaterThan(0)
    expect(Math.max(tiltX, tiltY)).toBeLessThanOrEqual(18)

    fireEvent.pointerLeave(market)
    expect(market.style.getPropertyValue('--tilt-x')).toBe('0deg')
    expect(market.style.getPropertyValue('--tilt-y')).toBe('0deg')
  })

  it('under reduced motion draws the pointer’s still frame once per frame, however often it moves', async () => {
    preferReducedMotion()
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue(
      DOMRect.fromRect({ width: 1200, height: 800 }),
    )
    const clears = vi.spyOn(CanvasRenderingContext2D.prototype, 'clearRect')
    renderScene()
    const market = await marketShown()
    runFrames()
    clears.mockClear()
    for (const x of [300, 310, 320, 330, 340]) fireEvent.pointerMove(market, { clientX: x, clientY: 200 })
    expect(clears).not.toHaveBeenCalled()
    expect(requested.size).toBe(1)
    runFrames()
    expect(clears).toHaveBeenCalledTimes(1)
    expect(requested.size).toBe(0)
  })

  it('holds the rotation while the pointer rests on the coin rail, and resumes it when it leaves', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    renderScene()
    const market = await marketShown()
    const rail = within(market).getByRole('group', { name: '选择币种' })

    fireEvent.pointerEnter(rail)
    act(() => {
      vi.advanceTimersByTime(27_000)
    })
    expect(within(rail).getByRole('button', { name: /^BTC/ })).toHaveAttribute('aria-pressed', 'true')

    fireEvent.pointerLeave(rail)
    act(() => {
      vi.advanceTimersByTime(9_000)
    })
    expect(within(rail).getByRole('button', { name: /^ETH/ })).toHaveAttribute('aria-pressed', 'true')
    vi.useRealTimers()
  })
})
