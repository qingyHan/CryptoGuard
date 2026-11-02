import { createFileRoute } from '@tanstack/react-router'

import { LineagePage, type LineagePageAddress } from '@/pages/lineage'

const KEYS = ['node', 'risk', 'category', 'q'] as const

/** Any signed-in account (the backend allows /api/lineage/** to all). */
export const Route = createFileRoute('/_workspace/data-lineage')({
  staticData: { title: '数据血缘' },
  // Text only; the page checks it. Every key is always returned: an omitted key would let the raw
  // value through from the address.
  validateSearch: (search: Record<string, unknown>): LineagePageAddress =>
    Object.fromEntries(
      KEYS.map((key) => {
        const value = search[key]
        return [key, typeof value === 'string' || typeof value === 'number' ? String(value) : undefined]
      }),
    ),
  component: LineageRoute,
})

function LineageRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <LineagePage
      platform={platform}
      address={address}
      onAddress={(next) => {
        void navigate({ search: next, replace: true })
      }}
    />
  )
}
