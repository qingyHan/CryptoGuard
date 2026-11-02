import { createFileRoute } from '@tanstack/react-router'

import { AlertsPage, type AlertsAddress } from '@/pages/alerts'

const KEYS = [
  'status',
  'symbol',
  'type',
  'severity',
  'read',
  'since',
  'sort',
  'page',
  'size',
  'alert',
  'tab',
  'view',
] as const

export const Route = createFileRoute('/_workspace/alerts')({
  staticData: { title: '预警管理' },
  // This definition is part of every first screen, so it only keeps text; the page reads it. Every key
  // is always returned: an omitted key would let the raw value through from the address.
  validateSearch: (search: Record<string, unknown>): AlertsAddress =>
    Object.fromEntries(
      KEYS.map((key) => {
        const value = search[key]
        return [key, typeof value === 'string' || typeof value === 'number' ? String(value) : undefined]
      }),
    ),
  component: AlertsRoute,
})

function AlertsRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <AlertsPage
      platform={platform}
      address={address}
      onAddress={(next) => {
        void navigate({ search: next, replace: true })
      }}
    />
  )
}
