import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
} from '@tanstack/react-router'
import { act, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'

import { RouteError } from '@/app/RouteError'
import { recentFrontendErrors, reportUncaughtErrors } from '@/shared/lib/telemetry'
import { Panel } from '@/shared/ui'

/** Throws while `broken` says so, the way a component fails on data it did not expect. */
function Fragile({ broken }: { broken: { current: boolean } }): React.JSX.Element {
  if (broken.current) throw new TypeError('price is undefined')
  return <p>报价 67,412.50</p>
}

// React reports caught render errors to the console as well; the reports under test are ours.
afterEach(() => {
  vi.restoreAllMocks()
})

describe('panel boundary', () => {
  it('keeps a failing panel’s error inside it, reports it, and draws the panel again on retry', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
    const user = userEvent.setup()
    const broken = { current: true }
    render(
      <>
        <Panel title="最新报价">
          <Fragile broken={broken} />
        </Panel>
        <Panel title="来源健康">
          <p>三个来源在线</p>
        </Panel>
      </>,
    )
    const failed = screen.getByRole('region', { name: '最新报价' })
    expect(within(failed).getByRole('alert')).toHaveTextContent('这一块内容出错了')
    expect(screen.getByRole('region', { name: '来源健康' })).toHaveTextContent('三个来源在线')
    expect(recentFrontendErrors().at(-1)).toMatchObject({
      scope: 'panel:最新报价',
      message: 'TypeError: price is undefined',
    })

    broken.current = false
    await user.click(within(failed).getByRole('button', { name: '重试' }))
    expect(failed).toHaveTextContent('报价 67,412.50')
  })
})

describe('route error page', () => {
  it('says the page did not open, keeps the frame around it, reports it and retries', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
    const user = userEvent.setup()
    const broken = { current: true }
    const root = createRootRoute({
      component: () => (
        <>
          <nav aria-label="主导航">导航</nav>
          <Outlet />
        </>
      ),
    })
    const page = createRoute({
      getParentRoute: () => root,
      path: '/market',
      component: () => <Fragile broken={broken} />,
    })
    const router = createRouter({
      routeTree: root.addChildren([page]),
      history: createMemoryHistory({ initialEntries: ['/market'] }),
      defaultErrorComponent: RouteError,
    })
    await router.load()
    render(<RouterProvider router={router} />)

    expect(await screen.findByRole('heading', { name: '这一页没有打开' })).toBeInTheDocument()
    expect(screen.getByRole('navigation', { name: '主导航' })).toBeInTheDocument()
    expect(recentFrontendErrors().some((error) => error.message === 'TypeError: price is undefined')).toBe(true)

    broken.current = false
    await user.click(screen.getByRole('button', { name: '重试' }))
    expect(await screen.findByText('报价 67,412.50')).toBeInTheDocument()
  })
})

describe('uncaught errors', () => {
  it('reports errors thrown outside React and promises nobody awaited, until it is stopped', () => {
    const stop = reportUncaughtErrors()
    const before = recentFrontendErrors().length
    act(() => {
      window.dispatchEvent(
        new ErrorEvent('error', { error: new RangeError('bad offset'), filename: 'chart.js', lineno: 12 }),
      )
      // The test DOM has no PromiseRejectionEvent: an event carrying the same `reason`.
      window.dispatchEvent(Object.assign(new Event('unhandledrejection'), { reason: new Error('stream closed') }))
    })
    const added = recentFrontendErrors().slice(before)
    expect(added.map((error) => [error.scope, error.message])).toEqual([
      ['window', 'RangeError: bad offset'],
      ['promise', 'Error: stream closed'],
    ])
    expect(added[0]?.extra).toEqual({ source: 'chart.js', line: 12 })

    // An error event without its error object (a script from elsewhere): its message is reported.
    act(() => {
      window.dispatchEvent(new ErrorEvent('error', { message: 'Script error.' }))
    })
    expect(recentFrontendErrors().at(-1)).toMatchObject({ scope: 'window', message: 'Script error.' })

    stop()
    window.dispatchEvent(new ErrorEvent('error', { message: 'after stop' }))
    expect(recentFrontendErrors().some((error) => error.message === 'after stop')).toBe(false)
  })
})
