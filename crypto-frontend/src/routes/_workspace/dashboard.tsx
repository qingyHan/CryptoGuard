import { createFileRoute } from '@tanstack/react-router'

import { DashboardPage } from '@/pages/dashboard'

export const Route = createFileRoute('/_workspace/dashboard')({
  staticData: { title: '运行总览' },
  component: DashboardRoute,
})

function DashboardRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  return <DashboardPage platform={platform} />
}
