import { QueryClientProvider, type QueryClient } from '@tanstack/react-query'
import { RouterProvider, createMemoryHistory } from '@tanstack/react-router'
import { render, type RenderResult } from '@testing-library/react'
import { StrictMode } from 'react'

import { createPlatform, type PlatformOptions } from '@/app/platform'
import { createQueryClient } from '@/app/query-client'
import { createAppRouter, type AppRouter } from '@/app/router'
import type { Platform } from '@/shared/lib/platform'

import { fakeRealtime } from './realtime'

export interface RenderRouteOptions {
  /** Entries of the in-memory history; the last one is the current location. */
  history: readonly string[]
  /**
   * Cross-tab coordination and the realtime transport for the platform. By default the rendered tab is
   * alone (no channel, no locks) and its realtime link never connects (a fake transport the test drives).
   */
  platform?: PlatformOptions
}

export interface RenderedRoute extends RenderResult {
  router: AppRouter
  platform: Platform
  /** The page's query cache, to check what reached it. */
  queryClient: QueryClient
}

/**
 * Renders the real route tree, configured exactly as in production, at the given location with a
 * fresh query cache and a fresh session. Like `main.tsx`, it renders in StrictMode, so effects that do
 * not survive being run twice fail here.
 */
export async function renderRoute({ history, platform: options }: RenderRouteOptions): Promise<RenderedRoute> {
  const queryClient = createQueryClient()
  const platform = createPlatform(queryClient, {
    channel: null,
    locks: null,
    realtime: fakeRealtime().open,
    ...options,
  })
  const router = createAppRouter(queryClient, platform, {
    history: createMemoryHistory({ initialEntries: [...history], initialIndex: history.length - 1 }),
  })
  await router.load()
  const result = render(
    <StrictMode>
      <QueryClientProvider client={queryClient}>
        <RouterProvider router={router} />
      </QueryClientProvider>
    </StrictMode>,
  )
  return { ...result, router, platform, queryClient }
}
