import type { QueryClient } from '@tanstack/react-query'

import type { Platform } from '@/shared/lib/platform'

/** Context available to every route's beforeLoad / loader and through useRouteContext. */
export interface RouterContext {
  queryClient: QueryClient
  platform: Platform
}
