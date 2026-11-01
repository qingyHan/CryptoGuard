import { createFileRoute, redirect } from '@tanstack/react-router'

import { hasAnyRole, sessionQueries } from '@/domains/session'
import { StoragePage, type StorageAddress } from '@/pages/storage'

/** Administrators and operators (the backend allows /api/admin/storage/** and /lifecycle/** to both). */
const STEWARDS = ['ROLE_ADMIN', 'ROLE_OPS']

export const Route = createFileRoute('/_workspace/storage-governance')({
  staticData: { title: '存储治理' },
  // Anyone else lands on the overview. When the profile cannot be read the page opens and the backend's
  // refusal is shown there instead.
  beforeLoad: async ({ context }) => {
    const profile = await context.queryClient.query(sessionQueries.me(context.platform)).catch(() => undefined)
    if (profile !== undefined && !hasAnyRole(profile.roles, STEWARDS))
      redirect({ to: '/dashboard', replace: true, throw: true })
  },
  // Text only; the page checks it. The key is always returned: an omitted key would let the raw value
  // through from the address.
  validateSearch: (search: Record<string, unknown>): StorageAddress => {
    const days = search['days']
    return { days: typeof days === 'string' || typeof days === 'number' ? String(days) : undefined }
  },
  component: StorageRoute,
})

function StorageRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <StoragePage
      platform={platform}
      address={address}
      onAddress={(next) => {
        void navigate({ search: next, replace: true })
      }}
    />
  )
}
