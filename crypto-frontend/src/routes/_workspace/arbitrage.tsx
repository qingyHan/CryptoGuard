import { createFileRoute } from '@tanstack/react-router'

import { ArbitragePage, type ArbitrageAddress } from '@/pages/arbitrage'

const KEYS = ['symbol', 'exchange', 'buy', 'sell', 'min', 'hours'] as const

export const Route = createFileRoute('/_workspace/arbitrage')({
  staticData: { title: '套利监控' },
  // Text only; the page checks it. Every key is always returned: an omitted key would let the raw
  // value through from the address.
  validateSearch: (search: Record<string, unknown>): ArbitrageAddress =>
    Object.fromEntries(
      KEYS.map((key) => {
        const value = search[key]
        return [key, typeof value === 'string' || typeof value === 'number' ? String(value) : undefined]
      }),
    ),
  component: ArbitrageRoute,
})

function ArbitrageRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <ArbitragePage
      platform={platform}
      address={address}
      onAddress={(next) => {
        void navigate({ search: next, replace: true })
      }}
    />
  )
}
