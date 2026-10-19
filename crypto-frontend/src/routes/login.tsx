import { createFileRoute, redirect } from '@tanstack/react-router'

import { DEFAULT_DESTINATION, isLoginReason, type LoginReason } from '@/domains/session'
import { AuthPage } from '@/pages/auth'

export interface LoginSearch {
  redirect?: string
  reason?: LoginReason
}

export const Route = createFileRoute('/login')({
  staticData: { title: '登录' },
  validateSearch: (search: Record<string, unknown>): LoginSearch => ({
    ...(typeof search['redirect'] === 'string' ? { redirect: search['redirect'] } : {}),
    ...(isLoginReason(search['reason']) ? { reason: search['reason'] } : {}),
  }),
  // A tab that already holds a token has nothing to do here. The page never renews a token for
  // itself, so an expired refresh cookie cannot bounce the user between here and a protected page.
  beforeLoad: ({ context }) => {
    if (context.platform.session.token() !== undefined) redirect({ href: DEFAULT_DESTINATION, throw: true })
  },
  component: LoginRoute,
})

function LoginRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const { redirect: destination, reason } = Route.useSearch()
  return <AuthPage platform={platform} mode="login" redirect={destination} reason={reason} />
}
