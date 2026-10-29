import { createFileRoute } from '@tanstack/react-router'

import { DqPage, type DqPageAddress } from '@/pages/dq'

const KEYS = ['symbol', 'exchange', 'reason', 'tab', 'source'] as const

export const Route = createFileRoute('/_workspace/dq-quarantine')({
  staticData: { title: '质量隔离台' },
  // Text only; the page checks it. Every key is always returned: an omitted key would let the raw
  // value through from the address.
  validateSearch: (search: Record<string, unknown>): DqPageAddress =>
    Object.fromEntries(
      KEYS.map((key) => {
        const value = search[key]
        return [key, typeof value === 'string' || typeof value === 'number' ? String(value) : undefined]
      }),
    ),
  component: DqRoute,
})

function DqRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <DqPage
      platform={platform}
      address={address}
      onAddress={(next) => {
        void navigate({ search: next, replace: true })
      }}
    />
  )
}
