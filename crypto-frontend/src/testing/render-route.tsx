import { QueryClientProvider } from '@tanstack/react-query'
import { RouterProvider, createMemoryHistory } from '@tanstack/react-router'
import { render, type RenderResult } from '@testing-library/react'

import { createQueryClient } from '@/app/query-client'
import { createAppRouter } from '@/app/router'

export interface RenderRouteOptions {
  /** Entries of the in-memory history; the last one is the current location. */
  history: readonly string[]
}

/** Renders the real route tree, configured exactly as in production, at the given location with a fresh query cache. */
export async function renderRoute({ history }: RenderRouteOptions): Promise<RenderResult> {
  const queryClient = createQueryClient()
  const router = createAppRouter(queryClient, {
    history: createMemoryHistory({ initialEntries: [...history], initialIndex: history.length - 1 }),
  })
  await router.load()
  return render(
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
}
