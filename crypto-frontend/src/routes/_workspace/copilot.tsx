import { createFileRoute } from '@tanstack/react-router'

import { useWorkspaceConversation } from '@/app/shell'
import { CopilotPage, type CopilotAddress } from '@/pages/copilot'

const KEYS = ['context', 'symbol', 'alertId', 'at', 'evidence', 'from'] as const

export const Route = createFileRoute('/_workspace/copilot')({
  staticData: { title: '智能研判' },
  // Text only; the page normalises the subject. Every key is always returned: an omitted key would let
  // the raw value through from the address.
  validateSearch: (search: Record<string, unknown>): CopilotAddress =>
    Object.fromEntries(
      KEYS.map((key) => {
        const value = search[key]
        return [key, typeof value === 'string' || typeof value === 'number' ? String(value) : undefined]
      }),
    ),
  component: CopilotRoute,
})

function CopilotRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  const conversation = useWorkspaceConversation()
  return (
    <CopilotPage
      platform={platform}
      conversation={conversation}
      address={address}
      onSubjectTaken={() => {
        void navigate({ search: {}, replace: true })
      }}
    />
  )
}
