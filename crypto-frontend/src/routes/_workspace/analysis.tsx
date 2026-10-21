import { createFileRoute } from '@tanstack/react-router'

import { AnalysisPage, type AnalysisAddress } from '@/pages/analysis'

const KEYS = ['symbol', 'tf', 'compare', 'run'] as const

export const Route = createFileRoute('/_workspace/analysis')({
  staticData: { title: '深度分析' },
  // Text only; the page checks it. Every key is always returned: an omitted key would let the raw
  // value through from the address.
  validateSearch: (search: Record<string, unknown>): AnalysisAddress =>
    Object.fromEntries(
      KEYS.map((key) => {
        const value = search[key]
        return [key, typeof value === 'string' || typeof value === 'number' ? String(value) : undefined]
      }),
    ),
  component: AnalysisRoute,
})

function AnalysisRoute(): React.JSX.Element {
  const { platform } = Route.useRouteContext()
  const address = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <AnalysisPage
      platform={platform}
      address={address}
      onAddress={(next) => {
        void navigate({ search: next, replace: true })
      }}
    />
  )
}
