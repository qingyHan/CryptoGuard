import { createFileRoute, redirect } from '@tanstack/react-router'

import { hasAnyRole, sessionQueries } from '@/domains/session'
import { SymbolsPage, type SymbolsAddress } from '@/pages/symbols'

const KEYS = ['view', 'q', 'status', 'page', 'size', 'ck', 'quote', 'min', 'scope'] as const

/** Only administrators manage pairs (the backend allows /api/symbol-config/** to ROLE_ADMIN alone). */
const ADMINS = ['ROLE_ADMIN']

export const Route = createFileRoute('/_workspace/symbol-management')({
  staticData: { title: '交易对管理' },
  // Anyone else lands on the overview. When the profile cannot be read the page opens and the backend's
  // refusal is shown there instead.
  beforeLoad: async ({ context }) => {
    const profile = await context.queryClient.query(sessionQueries.me(context.platform)).catch(() => undefined)
    if (profile !== undefined && !hasAnyRole(profile.roles, ADMINS))
      redirect({ to: '/dashboard', replace: true, throw: true })
  },
  // Text only; the page checks it. Every key is always returned: an omitted key would let the raw
  // value through from the address.
  validateSearch: (search: Record<string, unknown>): SymbolsAddress =>
    Object.fromEntries(
      KEYS.map((key) => {
        const value = search[key]
        return [key, typeof value === 'string' || typeof value === 'number' ? String(value) : undefined]
      }),
    ),
  component: SymbolsRoute,
})

function SymbolsRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <SymbolsPage
      platform={platform}
      address={address}
      onAddress={(next) => {
        void navigate({ search: next, replace: true })
      }}
    />
  )
}
