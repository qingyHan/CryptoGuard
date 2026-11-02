import { createFileRoute, redirect } from '@tanstack/react-router'

import { DEFAULT_DESTINATION } from '@/domains/session'
import { AuthPage } from '@/pages/auth'

export const Route = createFileRoute('/register')({
  staticData: { title: '注册' },
  // A tab that already holds a token has nothing to do here.
  beforeLoad: ({ context }) => {
    if (context.platform.session.token() !== undefined) redirect({ href: DEFAULT_DESTINATION, throw: true })
  },
  component: RegisterRoute,
})

function RegisterRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  return <AuthPage platform={platform} mode="register" />
}
