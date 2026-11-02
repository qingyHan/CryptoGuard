import { createFileRoute } from '@tanstack/react-router'

import { DashboardPage } from '@/pages/dashboard'

export interface DashboardSearch {
  /** The coin the price chart shows, as written in the address; the page checks it. */
  symbol?: string | undefined
  /** The candle width, as written in the address; the page checks it. */
  interval?: string | undefined
}

const textOf = (value: unknown): string | undefined => (typeof value === 'string' ? value : undefined)

export const Route = createFileRoute('/_workspace/dashboard')({
  staticData: { title: '运行总览' },
  // This definition is part of every first screen, so it only keeps text; the page reads it. Both keys
  // are always returned: an omitted key would let the raw value through from the address.
  validateSearch: (search: Record<string, unknown>): DashboardSearch => ({
    symbol: textOf(search['symbol']),
    interval: textOf(search['interval']),
  }),
  component: DashboardRoute,
})

function DashboardRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const { symbol, interval } = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <DashboardPage
      platform={platform}
      symbol={symbol}
      interval={interval}
      onSymbol={(next) => {
        void navigate({ search: (previous) => ({ ...previous, symbol: next }), replace: true })
      }}
      onInterval={(next) => {
        void navigate({ search: (previous) => ({ ...previous, interval: next }), replace: true })
      }}
    />
  )
}
