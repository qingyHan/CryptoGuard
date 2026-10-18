import { createFileRoute } from '@tanstack/react-router'

import { SettingsPage } from '@/pages/settings'

export const Route = createFileRoute('/_workspace/settings')({
  staticData: { title: '设置' },
  component: SettingsRoute,
})

function SettingsRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  return <SettingsPage platform={platform} />
}
