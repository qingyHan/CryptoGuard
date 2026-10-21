import { createFileRoute } from '@tanstack/react-router'

import { ModelsPage, type ModelsAddress } from '@/pages/models'

const KEYS = ['symbol', 'hours'] as const

export const Route = createFileRoute('/_workspace/models')({
  staticData: { title: '模型治理' },
  // Text only; the page checks it. Every key is always returned: an omitted key would let the raw
  // value through from the address.
  validateSearch: (search: Record<string, unknown>): ModelsAddress =>
    Object.fromEntries(
      KEYS.map((key) => {
        const value = search[key]
        return [key, typeof value === 'string' || typeof value === 'number' ? String(value) : undefined]
      }),
    ),
  component: ModelsRoute,
})

function ModelsRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <ModelsPage
      platform={platform}
      address={address}
      onAddress={(next) => {
        void navigate({ search: next, replace: true })
      }}
    />
  )
}
