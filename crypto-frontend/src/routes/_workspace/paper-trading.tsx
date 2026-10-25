import { createFileRoute } from '@tanstack/react-router'

import { PaperPage, type PaperAddress } from '@/pages/paper-trading'

export const Route = createFileRoute('/_workspace/paper-trading')({
  staticData: { title: '模拟盘' },
  // Text only; the page checks it. The key is always returned: an omitted key would let the raw value
  // through from the address.
  validateSearch: (search: Record<string, unknown>): PaperAddress => {
    const value = search['accountId']
    return { accountId: typeof value === 'string' || typeof value === 'number' ? String(value) : undefined }
  },
  component: PaperRoute,
})

function PaperRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <PaperPage
      platform={platform}
      address={address}
      onAddress={(next) => {
        void navigate({ search: next, replace: true })
      }}
    />
  )
}
