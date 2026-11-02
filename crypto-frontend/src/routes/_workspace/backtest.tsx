import { createFileRoute } from '@tanstack/react-router'

import { BacktestPage, type BacktestAddress } from '@/pages/backtest'

const KEYS = ['run', 'compare'] as const

export const Route = createFileRoute('/_workspace/backtest')({
  staticData: { title: '策略回测' },
  // Text only; the page checks it. Every key is always returned: an omitted key would let the raw
  // value through from the address.
  validateSearch: (search: Record<string, unknown>): BacktestAddress =>
    Object.fromEntries(
      KEYS.map((key) => {
        const value = search[key]
        return [key, typeof value === 'string' || typeof value === 'number' ? String(value) : undefined]
      }),
    ),
  component: BacktestRoute,
})

function BacktestRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <BacktestPage
      platform={platform}
      address={address}
      onAddress={(change) => {
        void navigate({ search: (current) => change(current), replace: true })
      }}
    />
  )
}
