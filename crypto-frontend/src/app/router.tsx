import type { QueryClient } from '@tanstack/react-query'
import { createRouter, type RouterHistory } from '@tanstack/react-router'

import type { Platform } from '@/shared/lib/platform'

import { routeTree } from './route-tree.gen'

export interface AppRouterOptions {
  /** Defaults to the browser history; tests pass a memory history. */
  history?: RouterHistory
}

function buildRouter(queryClient: QueryClient, platform: Platform, { history }: AppRouterOptions) {
  return createRouter({
    routeTree,
    context: { queryClient, platform },
    ...(history === undefined ? {} : { history }),
    defaultPreload: 'intent',
    // Query owns caching: the router always asks loaders again and they read from the query cache.
    defaultPreloadStaleTime: 0,
    scrollRestoration: true,
  })
}

export type AppRouter = ReturnType<typeof buildRouter>

/** The single router factory, shared by the application and by route-level tests. */
export function createAppRouter(
  queryClient: QueryClient,
  platform: Platform,
  options: AppRouterOptions = {},
): AppRouter {
  return buildRouter(queryClient, platform, options)
}

declare module '@tanstack/react-router' {
  interface Register {
    router: AppRouter
  }
  interface StaticDataRouteOption {
    /** The page's name for the document title, `<title> · CryptoGuard`; the deepest match that has one wins. */
    title?: string
  }
}
