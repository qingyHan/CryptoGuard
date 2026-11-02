import {
  Outlet,
  createRootRouteWithContext,
  lazyRouteComponent,
  rootRouteId,
  useRouterState,
} from '@tanstack/react-router'
import { useEffect } from 'react'

import type { RouterContext } from '@/app/router-context'

const PRODUCT = 'CryptoGuard'
const NOT_FOUND = '页面不存在'

/** Names the document after the page, so tabs, history and screen readers can tell pages apart. */
function Root(): React.JSX.Element {
  const title = useRouterState({
    // Every page lives below the root, so matching nothing below it is the not-found page.
    select: (state) =>
      state.matches.at(-1)?.routeId === rootRouteId
        ? NOT_FOUND
        : state.matches.findLast((match) => match.staticData.title !== undefined)?.staticData.title,
  })
  useEffect(() => {
    document.title = title === undefined ? PRODUCT : `${title} · ${PRODUCT}`
  }, [title])
  return <Outlet />
}

export const Route = createRootRouteWithContext<RouterContext>()({
  component: Root,
  // Its own chunk: the root route is never split automatically, and every first screen loads the root.
  notFoundComponent: lazyRouteComponent(() => import('@/pages/not-found'), 'NotFoundPage'),
})
