import { QueryClientProvider } from '@tanstack/react-query'
import { RouterProvider, createMemoryHistory } from '@tanstack/react-router'
import { render, type RenderResult } from '@testing-library/react'

import { createPlatform, type PlatformOptions } from '@/app/platform'
import { createQueryClient } from '@/app/query-client'
import { createAppRouter, type AppRouter } from '@/app/router'
import type { Platform } from '@/shared/lib/platform'

export interface RenderRouteOptions {
  /** Entries of the in-memory history; the last one is the current location. */
  history: readonly string[]
  /** Cross-tab coordination for the platform; by default the rendered tab is alone (no channel, no locks). */
  platform?: PlatformOptions
}

export interface RenderedRoute extends RenderResult {
  router: AppRouter
  platform: Platform
}

/**
 * Renders the real route tree, configured exactly as in production, at the given location with a
 * fresh query cache and a fresh session.
 */
export async function renderRoute({ history, platform: options }: RenderRouteOptions): Promise<RenderedRoute> {
  const queryClient = createQueryClient()
  const platform = createPlatform(queryClient, { channel: null, locks: null, ...options })
  const router = createAppRouter(queryClient, platform, {
    history: createMemoryHistory({ initialEntries: [...history], initialIndex: history.length - 1 }),
  })
  await router.load()
  const result = render(
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return { ...result, router, platform }
}
