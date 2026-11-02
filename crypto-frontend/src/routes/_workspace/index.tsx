import { createFileRoute, redirect } from '@tanstack/react-router'

import { DEFAULT_DESTINATION } from '@/domains/session'

/** The bare address opens the default workspace. */
export const Route = createFileRoute('/_workspace/')({
  beforeLoad: () => {
    redirect({ href: DEFAULT_DESTINATION, replace: true, throw: true })
  },
})
