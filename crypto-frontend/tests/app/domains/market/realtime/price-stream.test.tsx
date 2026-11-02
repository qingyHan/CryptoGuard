import { QueryClientProvider } from '@tanstack/react-query'
import { act, renderHook, waitFor } from '@testing-library/react'
import { http } from 'msw'
import { beforeEach, describe, expect, it, vi } from 'vitest'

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

beforeEach(() => {
  requested.clear()
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback): number => {
    const id = frameIds
    frameIds += 1
    requested.set(id, callback)
    return id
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
  return { realtime, btc, eth, renders, snapshot }
}

describe('useFusedQuote', () => {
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
