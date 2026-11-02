import { QueryClientProvider } from '@tanstack/react-query'
import { RouterProvider } from '@tanstack/react-router'

import { errorReportingUrl } from '@/shared/lib/env'

import { createPlatform, invalidatedDestination, reportErrorsTo } from './platform'
import { createQueryClient } from './query-client'
import { createAppRouter } from './router'

reportErrorsTo(errorReportingUrl)

const queryClient = createQueryClient()
const platform = createPlatform(queryClient)
const router = createAppRouter(queryClient, platform)

// Another tab signed in or out: reload into the sign-in page so nothing of the old session survives.
platform.session.onInvalidated((reason) => {
  location.replace(invalidatedDestination(reason, location))
})

export function App(): React.JSX.Element {
  return (
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>
  )
}
