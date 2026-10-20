import { createFileRoute } from '@tanstack/react-router'

import type { CandleInterval } from '@/domains/market'
import { MarketPage } from '@/pages/market'

const INTERVALS: readonly CandleInterval[] = ['1m', '5m', '15m', '1h', '4h', '1d']
const DEFAULT_INTERVAL: CandleInterval = '1h'

export interface MarketSearch {
  symbol?: string | undefined
  interval?: CandleInterval | undefined
}

const intervalOf = (value: unknown): CandleInterval | undefined => INTERVALS.find((interval) => interval === value)

export const Route = createFileRoute('/_workspace/market')({
  staticData: { title: '行情中心' },
  // An interval the page does not offer is dropped, so the page opens on its default; the pair is read
  // by the page itself (this definition is part of every first screen). Both keys are always returned:
  // an omitted key would let the raw value through from the address.
  validateSearch: (search: Record<string, unknown>): MarketSearch => ({
    symbol: typeof search['symbol'] === 'string' ? search['symbol'] : undefined,
    interval: intervalOf(search['interval']),
  }),
  component: MarketRoute,
})

function MarketRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const { symbol, interval = DEFAULT_INTERVAL } = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <MarketPage
      platform={platform}
      symbol={symbol}
      interval={interval}
      onSymbol={(next) => {
        void navigate({ search: (previous) => ({ ...previous, symbol: next }) })
      }}
      onInterval={(next) => {
        void navigate({ search: (previous) => ({ ...previous, interval: next }) })
      }}
    />
  )
}
