import { createFileRoute } from '@tanstack/react-router'

import { StrategiesPage, type StrategiesAddress } from '@/pages/strategies'

const KEYS = ['q', 'type', 'state'] as const

export const Route = createFileRoute('/_workspace/strategies')({
  staticData: { title: '策略配置' },
  // Text only; the page checks it. Every key is always returned: an omitted key would let the raw
  // value through from the address.
  validateSearch: (search: Record<string, unknown>): StrategiesAddress =>
    Object.fromEntries(
      KEYS.map((key) => {
        const value = search[key]
        return [key, typeof value === 'string' || typeof value === 'number' ? String(value) : undefined]
      }),
    ),
  component: StrategiesRoute,
})

function StrategiesRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <StrategiesPage
      platform={platform}
      address={address}
      onAddress={(next) => {
        void navigate({ search: next, replace: true })
      }}
    />
  )
}
