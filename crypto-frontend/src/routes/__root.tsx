import { Outlet, createRootRouteWithContext, lazyRouteComponent } from '@tanstack/react-router'

import type { RouterContext } from '@/app/router-context'

export const Route = createRootRouteWithContext<RouterContext>()({
  component: Outlet,
  // Its own chunk: the root route is never split automatically, and every first screen loads the root.
  notFoundComponent: lazyRouteComponent(() => import('@/pages/not-found'), 'NotFoundPage'),
})
