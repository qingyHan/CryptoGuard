import type { QueryClient } from '@tanstack/react-query'

/** Context available to every route's beforeLoad / loader. */
export interface RouterContext {
  queryClient: QueryClient
}
