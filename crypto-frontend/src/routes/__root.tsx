import { Outlet, createRootRouteWithContext } from '@tanstack/react-router'

import type { RouterContext } from '@/app/router-context'
import { NotFoundPage } from '@/pages/not-found'

export const Route = createRootRouteWithContext<RouterContext>()({
  component: Outlet,
  notFoundComponent: NotFoundPage,
})
