import { GearSixIcon } from '@phosphor-icons/react/dist/csr/GearSix'
import { SwatchesIcon } from '@phosphor-icons/react/dist/csr/Swatches'
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
} from '@tanstack/react-router'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'

import { GroupMenu } from '@/app/shell/GroupMenu'
import type { NavigationGroup } from '@/app/shell/navigation'

const GROUP: NavigationGroup = {
  id: 'operate',
  label: '数据与运行',
  entries: [
    { to: '/settings', label: '设置', keywords: [], icon: GearSixIcon, group: 'operate' },
    { to: '/design', label: '设计走查', keywords: [], icon: SwatchesIcon, group: 'operate' },
  ],
}

/** The menu in a router of its own, at `path`, with an outside element to click on. */
async function renderAt(path: string): Promise<void> {
  const root = createRootRoute({
    component: () => (
      <>
        <GroupMenu group={GROUP} />
        <p>页面</p>
        <button type="button">之后的控件</button>
        <Outlet />
      </>
    ),
  })
  const pages = ['/settings', '/design', '/elsewhere'].map((route) =>
    createRoute({ getParentRoute: () => root, path: route, component: () => null }),
  )
  const router = createRouter({
    routeTree: root.addChildren(pages),
    history: createMemoryHistory({ initialEntries: [path] }),
  })
  await router.load()
  render(<RouterProvider router={router} />)
  await screen.findByRole('button', { name: /^数据与运行/ })
}

describe('GroupMenu', () => {
  it('opens the group as a list of its pages and closes when one is followed', async () => {
    const user = userEvent.setup()
    await renderAt('/elsewhere')
    const trigger = screen.getByRole('button', { name: '数据与运行' })
    expect(trigger).toHaveAttribute('aria-expanded', 'false')

    await user.click(trigger)

    expect(trigger).toHaveAttribute('aria-expanded', 'true')
    const list = screen.getByRole('list', { name: '数据与运行' })
    expect(
      within(list)
        .getAllByRole('link')
        .map((link) => link.textContent),
    ).toEqual(['设置', '设计走查'])
    await user.click(within(list).getByRole('link', { name: '设计走查' }))
    expect(trigger).toHaveAttribute('aria-expanded', 'false')
  })

  it('says in words that it is current while one of its pages is open, and marks that page', async () => {
    const user = userEvent.setup()
    await renderAt('/settings')
    const trigger = screen.getByRole('button', { name: '数据与运行（当前所在）' })

    await user.click(trigger)
    expect(screen.getByRole('link', { name: '设置' })).toHaveAttribute('aria-current', 'page')
  })

  it('does not call itself current while another page is open', async () => {
    await renderAt('/elsewhere')

    expect(screen.getByRole('button', { name: '数据与运行' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /当前所在/ })).not.toBeInTheDocument()
  })

  it('closes when focus moves past it with the keyboard', async () => {
    const user = userEvent.setup()
    await renderAt('/elsewhere')
    const trigger = screen.getByRole('button', { name: '数据与运行' })
    await user.click(trigger)

    await user.tab()
    await user.tab()
    expect(trigger).toHaveAttribute('aria-expanded', 'true')
    await user.tab()

    expect(screen.getByRole('button', { name: '之后的控件' })).toHaveFocus()
    expect(trigger).toHaveAttribute('aria-expanded', 'false')
  })

  it('closes on Escape, giving focus back to its button, and on a click elsewhere', async () => {
    const user = userEvent.setup()
    await renderAt('/elsewhere')
    const trigger = screen.getByRole('button', { name: '数据与运行' })

    await user.click(trigger)
    await user.keyboard('{Escape}')
    expect(trigger).toHaveAttribute('aria-expanded', 'false')
    expect(trigger).toHaveFocus()

    await user.click(trigger)
    await user.keyboard('{Enter}')
    await user.click(screen.getByText('页面'))
    expect(trigger).toHaveAttribute('aria-expanded', 'false')
  })

  it('ignores other keys while open', async () => {
    const user = userEvent.setup()
    await renderAt('/elsewhere')
    const trigger = screen.getByRole('button', { name: '数据与运行' })

    await user.click(trigger)
    await user.keyboard('a')
    expect(trigger).toHaveAttribute('aria-expanded', 'true')
  })
})
