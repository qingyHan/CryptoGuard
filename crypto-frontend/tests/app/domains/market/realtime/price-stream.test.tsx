import { QueryClientProvider } from '@tanstack/react-query'
import { act, renderHook, waitFor } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { createPlatform } from '@/app/platform'
import { createQueryClient } from '@/app/query-client'
import { marketQueries, useFusedQuote } from '@/domains/market'
import { createRealtimeHub, RealtimeProvider } from '@/shared/lib/realtime'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'
import { fakeRealtime } from '@test/realtime'

/** Frames the store asked for; `nextFrame` plays them as the browser would. */
const requested = new Map<number, FrameRequestCallback>()
let frameIds = 1

afterEach(() => {
  vi.useRealTimers()
})

beforeEach(() => {
  requested.clear()
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback): number => {
    const id = frameIds
    frameIds += 1
    requested.set(id, callback)
    return id
  })
  vi.stubGlobal('cancelAnimationFrame', (id: number): void => {
    requested.delete(id)
  })
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/market/price', ({ request }) =>
      respondWith(
        new URL(request.url).searchParams.get('symbol') === 'ETH-USDT' ? 'market/price.eth' : 'market/price.btc',
      ),
    ),
  )
})

function nextFrame(): void {
  const due = [...requested.values()]
  requested.clear()
  act(() => {
    for (const callback of due) callback(performance.now())
  })
}

const push = (fusedPrice: number, minute: number, symbol = 'BTC-USDT') => ({
  stdSymbol: symbol,
  fusedPrice,
  timestamp: `2026-10-18T02:${String(minute).padStart(2, '0')}:00Z`,
  sourcePrices: { binance: fusedPrice, okx: fusedPrice },
  sourceTrust: { binance: 1, okx: 1 },
  sourceRollingTrust: { binance: {}, okx: {} },
  sourceEventTimes: {},
})

/** Renders `useFusedQuote` for BTC and ETH side by side over one live link, counting renders of each. */
async function renderQuotes() {
  const queryClient = createQueryClient()
  const platform = createPlatform(queryClient, { channel: null, locks: null })
  const realtime = fakeRealtime()
  const hub = createRealtimeHub({
    open: realtime.open,
    token: () => 'token',
    renew: async () => 'rejected',
  })
  hub.start()
  await waitFor(() => {
    expect(realtime.lastAuthorization()).toBe('Bearer token')
  })
  act(() => {
    realtime.connect()
  })
  const renders = { btc: 0, eth: 0 }
  const wrapper = ({ children }: { children: React.ReactNode }): React.JSX.Element => (
    <QueryClientProvider client={queryClient}>
      <RealtimeProvider value={hub}>{children}</RealtimeProvider>
    </QueryClientProvider>
  )
  const btc = renderHook(
    () => {
      renders.btc += 1
      return useFusedQuote(platform, 'BTC-USDT', true)
    },
    { wrapper },
  )
  const eth = renderHook(
    () => {
      renders.eth += 1
      return useFusedQuote(platform, 'ETH-USDT', true)
    },
    { wrapper },
  )
  await waitFor(() => {
    expect(btc.result.current.quote?.price).toBe(67_412.5)
    expect(eth.result.current.quote?.price).toBe(3486.72)
  })
  const snapshot = (symbol: string) =>
    queryClient.getQueryData(marketQueries.fusedPrice(platform, symbol, true).queryKey)
  return { realtime, btc, eth, renders, snapshot, queryClient, platform, hub, wrapper }
}

describe('useFusedQuote', () => {
  it('shares one intake per symbol until the last reader leaves, without resubscribing on price changes', async () => {
    const { realtime, btc, eth, platform, hub, wrapper } = await renderQuotes()
    const intake = vi.spyOn(hub, 'subscribe')
    const sibling = renderHook(() => useFusedQuote(platform, 'BTC-USDT', true), { wrapper })
    expect(intake).not.toHaveBeenCalled()
    btc.unmount()
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', push(68_000, 6))
    })
    nextFrame()
    expect(sibling.result.current.quote?.price).toBe(68_000)
    expect(intake).not.toHaveBeenCalled()
    expect(realtime.subscribed()).toContain('/topic/price/BTC-USDT')
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', {
        symbol: 'BTC-USDT',
        availability: 'UNAVAILABLE',
        generatedAt: Date.now(),
      })
    })
    sibling.unmount()
    expect(realtime.subscribed()).not.toContain('/topic/price/BTC-USDT')
    expect(realtime.subscribed()).toContain('/topic/price/ETH-USDT')
    eth.unmount()
    expect(requested.size).toBe(0)
    const returning = renderHook(() => useFusedQuote(platform, 'BTC-USDT', true), { wrapper })
    expect(returning.result.current.quote).toBeUndefined()
    expect(returning.result.current.unavailable).toBe(true)
    returning.unmount()
  })

  it('never exposes an already expired first update as current after waiting without a deadline', async () => {
    const { realtime, btc, eth } = await renderQuotes()
    vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] })
    const generation = Date.now()
    act(() => {
      vi.advanceTimersByTime(5000)
      realtime.deliver('/topic/price/BTC-USDT', {
        ...push(68_000, 6),
        timestamp: new Date(generation).toISOString(),
        generatedAt: generation,
        availability: 'AVAILABLE',
        validUntil: generation + 1000,
      })
    })
    nextFrame()
    expect(btc.result.current.quote).toMatchObject({ availability: 'UNAVAILABLE', price: 68_000 })
    btc.unmount()
    eth.unmount()
  })

  it('withdraws without a price, rejects older pushes and REST answers, and accepts a later recovery', async () => {
    const { realtime, btc, queryClient, platform } = await renderQuotes()
    const generation = Date.now()
    const available = {
      ...push(68_000, 6),
      generatedAt: generation,
      availability: 'AVAILABLE',
      validUntil: generation + 60_000,
    }
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', available)
    })
    nextFrame()
    expect(btc.result.current.quote?.availability).toBe('AVAILABLE')
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', {
        symbol: 'BTC-USDT',
        availability: 'UNAVAILABLE',
        generatedAt: generation + 1,
      })
    })
    nextFrame()
    expect(btc.result.current.quote).toBeUndefined()
    expect(btc.result.current.failed).toBe(false)
    expect(btc.result.current.unavailable).toBe(true)
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', available)
    })
    nextFrame()
    server.use(
      http.get('/api/market/price', () =>
        HttpResponse.json({ code: 200, data: { ...available, symbol: 'BTC-USDT', price: 68_000 } }),
      ),
    )
    await act(async () => {
      await queryClient.refetchQueries({ queryKey: marketQueries.fusedPrice(platform, 'BTC-USDT', true).queryKey })
    })
    expect(btc.result.current.quote).toBeUndefined()
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', { ...available, fusedPrice: 68_100, generatedAt: generation + 2 })
    })
    nextFrame()
    expect(btc.result.current.quote?.price).toBe(68_100)
    expect(btc.result.current.failed).toBe(false)
    expect(btc.result.current.unavailable).toBe(false)
  })

  it('expires at the source deadline without another frame, retaining only a reference price', async () => {
    const { realtime, btc, eth } = await renderQuotes()
    vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] })
    const generation = Date.now()
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', {
        ...push(68_000, 6),
        generatedAt: generation,
        availability: 'AVAILABLE',
        validUntil: generation + 1000,
      })
    })
    nextFrame()
    expect(btc.result.current.quote?.availability).toBe('AVAILABLE')
    act(() => {
      vi.advanceTimersByTime(999)
    })
    expect(btc.result.current.quote?.availability).toBe('AVAILABLE')
    act(() => {
      vi.advanceTimersByTime(1)
    })
    expect(btc.result.current.quote).toMatchObject({ availability: 'UNAVAILABLE', price: 68_000 })
    btc.unmount()
    eth.unmount()
  })

  it('uses the pushed calculation’s own detail instead of grafting earlier REST statistics onto it', async () => {
    const { realtime, btc } = await renderQuotes()
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', {
        ...push(68_000, 6),
        confidence: 0.6,
        sourceWeights: { binance: 0.9, okx: 0.1 },
        connectedSourceCount: 2,
        selectedSourceCount: 3,
      })
    })
    nextFrame()
    expect(btc.result.current.quote?.detail?.confidence).toBe(0.6)
    expect(btc.result.current.quote?.detail?.weights.get('binance')).toBe(0.9)
    expect(btc.result.current.quote?.change5m).toBeUndefined()
  })
  it('shows the newest of a frame’s pushes on the next frame, re-rendering once [A-R7-11→M35]', async () => {
    const { realtime, btc, renders } = await renderQuotes()
    const before = renders.btc

    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', push(67_500, 6))
      realtime.deliver('/topic/price/BTC-USDT', push(67_520, 7))
      realtime.deliver('/topic/price/BTC-USDT', push(67_540, 8))
    })
    expect(btc.result.current.quote?.price).toBe(67_412.5)
    expect(requested.size).toBe(1)

    nextFrame()
    expect(btc.result.current.quote?.price).toBe(67_540)
    expect(renders.btc).toBe(before + 1)
  })

  it('keeps pushes out of the query cache, which holds the REST snapshot [A-R7-11→M35] [A-R7-13→M35]', async () => {
    const { realtime, snapshot } = await renderQuotes()

    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', push(67_500, 6))
    })
    nextFrame()

    expect(snapshot('BTC-USDT')?.price).toBe(67_412.5)
  })

  it('wakes only the readers of the symbol that moved', async () => {
    const { realtime, eth, renders } = await renderQuotes()
    const ethBefore = renders.eth
    const ethQuote = eth.result.current.quote

    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', push(67_500, 6))
    })
    nextFrame()

    expect(renders.eth).toBe(ethBefore)
    expect(eth.result.current.quote).toBe(ethQuote)
  })

  it('ignores a push older than what is shown, another symbol’s push, and anything that is not a price [A-R7-21] [A-R7-22]', async () => {
    const { realtime, btc } = await renderQuotes()
    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', push(67_500, 6))
    })
    nextFrame()

    act(() => {
      realtime.deliver('/topic/price/BTC-USDT', push(60_000, 0))
      realtime.deliver('/topic/price/BTC-USDT', push(1, 9, 'ETH-USDT'))
      realtime.deliver('/topic/price/BTC-USDT', 'not a price')
    })
    nextFrame()

    expect(btc.result.current.quote?.price).toBe(67_500)
    expect(requested.size).toBe(0)
  })
})
