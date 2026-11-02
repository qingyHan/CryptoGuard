import { Outlet, createFileRoute, redirect } from '@tanstack/react-router'

import { WorkspaceShell } from '@/app/shell'

/**
 * Every signed-in workspace sits under this layout. Its guard needs a token: one in memory, or one the
 * refresh cookie can renew (once, shared across tabs, and not again during the cool-down after a
 * failure). Without one, the user signs in and comes back to the page they asked for; when the service
 * could not be reached to renew it, the sign-in page says so rather than looking like a sign-out.
 */
export const Route = createFileRoute('/_workspace')({
  beforeLoad: async ({ context, location }) => {
    const { session } = context.platform
    if (session.token() !== undefined) return
    const outcome = await session.renew()
    if (outcome === 'renewed') return
    redirect({
      to: '/login',
      search: { redirect: location.href, ...(outcome === 'unavailable' ? { reason: 'unavailable' } : {}) },
      throw: true,
    })
  },
  component: WorkspaceLayout,
})

function WorkspaceLayout(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  return (
    <WorkspaceShell platform={platform}>
      <Outlet />
    </WorkspaceShell>
  )
}
