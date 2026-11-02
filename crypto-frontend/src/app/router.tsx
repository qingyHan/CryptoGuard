import type { QueryClient } from '@tanstack/react-query'
import { createRouter, lazyRouteComponent, type ErrorComponentProps, type RouterHistory } from '@tanstack/react-router'
import { useEffect } from 'react'

import type { Platform } from '@/shared/lib/platform'
import { reportFrontendError } from '@/shared/lib/telemetry'
import { Button } from '@/shared/ui'

import { routeTree } from './route-tree.gen'

/**
 * What stands in for the page-level error when its own chunk cannot be fetched either, as when the
 * failure is the network itself: said plainly, with a reload that fetches everything again.
 */
function UnloadedRouteError({ error }: ErrorComponentProps): React.JSX.Element {
  useEffect(() => {
    reportFrontendError('route', error)
  }, [error])
  return (
    <div role="alert" className="flex flex-col items-start gap-3 px-4 pt-12 pb-20 lg:px-8">
      <h1 className="text-xl font-semibold text-text-1">这一页没有打开</h1>
      <p className="text-sm text-text-2">页面没有加载成功，网络可能已经断开。恢复后重新加载即可。</p>
      <Button
        onClick={() => {
          location.reload()
        }}
      >
        重新加载
      </Button>
    </div>
  )
}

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
    // A page that fails says so in place and can be retried; the workspace around it stays. Its own
    // chunk, fetched only when a page fails, so no first screen carries it; when that chunk cannot be
    // fetched either, a small stand-in says so.
    defaultErrorComponent: lazyRouteComponent(
      () => import('./RouteError').catch(() => ({ RouteError: UnloadedRouteError })),
      'RouteError',
    ),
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
