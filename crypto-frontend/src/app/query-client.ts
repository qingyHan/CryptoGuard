import { QueryClient } from '@tanstack/react-query'

/**
 * One QueryClient per application instance. Domain modules declare their own
 * staleTime / refetch policies through queryOptions; these are only safe defaults.
 */
export function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 15_000,
        retry: 1,
        refetchOnWindowFocus: false,
      },
      mutations: {
        retry: 0,
      },
    },
  })
}
