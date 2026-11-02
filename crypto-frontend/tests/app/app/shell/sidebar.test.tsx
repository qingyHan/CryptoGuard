import { GaugeIcon } from '@phosphor-icons/react/dist/csr/Gauge'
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
import { act, fireEvent, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import { describe, expect, it } from 'vitest'

import type { Navigation } from '@/app/shell/navigation'
import { Sidebar } from '@/app/shell/Sidebar'

const NAVIGATION: Navigation = {
  groups: [
    {
      id: 'observe',
      label: '观察',
      entries: [{ to: '/dashboard', label: '运行总览', keywords: [], icon: GaugeIcon, group: 'observe' }],
    },
    {
      id: 'operate',
      label: '数据与运行',
      entries: [{ to: '/design', label: '设计走查', keywords: [], icon: SwatchesIcon, group: 'operate' }],
    },
  ],
  footer: [{ to: '/settings', label: '设置', keywords: [], icon: GearSixIcon, group: 'footer' }],
  paletteOnly: [],
}

/** The sidebar with its own state, as the shell keeps it, in a router of its own at `path`. */
function Harness({ initialFolded }: { initialFolded: boolean }): React.JSX.Element {
  const [folded, setFolded] = useState(initialFolded)
  const [width, setWidth] = useState(240)
  return (
    <>
      <Sidebar navigation={NAVIGATION} folded={folded} onFold={setFolded} width={width} onWidth={setWidth} />
      <output aria-label="状态">{`${folded ? '折叠' : '展开'} ${String(width)}`}</output>
      <Outlet />
    </>
  )
}

async function renderAt(path: string, initialFolded = false): Promise<void> {
  const root = createRootRoute({ component: () => <Harness initialFolded={initialFolded} /> })
  const pages = ['/', '/dashboard', '/design', '/settings'].map((route) =>
    createRoute({ getParentRoute: () => root, path: route, component: () => null }),
  )
  const router = createRouter({
    routeTree: root.addChildren(pages),
    history: createMemoryHistory({ initialEntries: [path] }),
  })
  await router.load()
  render(<RouterProvider router={router} />)
  await screen.findByRole('complementary', { name: '侧栏' })
}

/** The name the rail shows beside an icon, when it shows one. */
const hint = (label: string): HTMLElement | null => screen.queryByText(label, { selector: '[aria-hidden="true"]' })

const state = (): string => screen.getByRole('status', { name: '状态' }).textContent

describe('Sidebar', () => {
  it('lists the task groups under their headings, says which holds the open page and marks that page [A-W7-02→M69] [A-W7-08→M69] [A-W7-12→M69]', async () => {
    await renderAt('/design')
    const navigation = screen.getByRole('navigation', { name: '主导航' })
    expect(
      within(navigation)
        .getAllByRole('heading', { level: 2 })
        .map((heading) => heading.textContent),
    ).toEqual(['观察', '数据与运行（当前所在）'])
    expect(within(navigation).getByRole('region', { name: /^数据与运行/ })).toContainElement(
      within(navigation).getByRole('link', { name: '设计走查' }),
    )
    expect(within(navigation).getByRole('link', { name: '设计走查' })).toHaveAttribute('aria-current', 'page')
    expect(within(navigation).getByRole('link', { name: '运行总览' })).not.toHaveAttribute('aria-current')
    // Settings sit apart, at the foot.
    expect(within(navigation).queryByRole('link', { name: '设置' })).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: '设置' })).toBeInTheDocument()
  })

  it('folds to an icon rail that keeps every name readable, names an icon beside it on focus, and unfolds [A-W7-03] [A-W7-31]', async () => {
    const user = userEvent.setup()
    await renderAt('/dashboard')
    const fold = screen.getByRole('button', { name: '收起侧栏' })
    expect(fold).toHaveAttribute('aria-expanded', 'true')
    expect(fold).toHaveAttribute('aria-keyshortcuts', 'Control+B Meta+B')

    await user.click(fold)
    expect(state()).toBe('折叠 240')
    const unfold = screen.getByRole('button', { name: '展开侧栏' })
    expect(unfold).toHaveAttribute('aria-expanded', 'false')
    expect(screen.getByRole('complementary', { name: '侧栏' })).toHaveStyle({ width: '64px' })
    // The names stay with the links; the group headings stay for assistive technology.
    const link = screen.getByRole('link', { name: '运行总览' })
    expect(screen.getAllByRole('heading', { level: 2 })).toHaveLength(2)
    expect(screen.queryByRole('slider', { name: '调整侧栏宽度' })).not.toBeInTheDocument()

    act(() => {
      link.focus()
    })
    expect(screen.getByText('运行总览', { selector: '[aria-hidden="true"]' })).toBeInTheDocument()
    act(() => {
      link.blur()
    })
    expect(screen.queryByText('运行总览', { selector: '[aria-hidden="true"]' })).not.toBeInTheDocument()

    await user.click(unfold)
    expect(state()).toBe('展开 240')
    expect(screen.getByRole('complementary', { name: '侧栏' })).toHaveStyle({ width: '240px' })
  })

  it('on the rail names the toggle beside it on focus, and takes a hint down once the icons scroll', async () => {
    await renderAt('/dashboard', true)
    act(() => {
      screen.getByRole('button', { name: '展开侧栏' }).focus()
    })
    expect(hint('展开侧栏')).toBeInTheDocument()

    act(() => {
      screen.getByRole('link', { name: '运行总览' }).focus()
    })
    expect(hint('运行总览')).toBeInTheDocument()
    fireEvent.scroll(screen.getByRole('navigation', { name: '主导航' }))
    expect(hint('运行总览')).not.toBeInTheDocument()
  })

  it('resizes from its edge, a slider stepping by the keyboard within its range', async () => {
    const user = userEvent.setup()
    await renderAt('/dashboard')
    const edge = screen.getByRole('slider', { name: '调整侧栏宽度' })
    expect(edge).toHaveAttribute('aria-valuetext', '240 像素')
    edge.focus()
    await user.keyboard('{ArrowRight}{ArrowRight}')
    expect(state()).toBe('展开 256')
    await user.keyboard('{ArrowLeft}')
    expect(state()).toBe('展开 248')
    await user.keyboard('{End}')
    expect(state()).toBe('展开 320')
    await user.keyboard('{Home}')
    expect(state()).toBe('展开 208')
    expect(screen.getByRole('complementary', { name: '侧栏' })).toHaveStyle({ width: '208px' })
  })

  it('follows a drag of its edge, shows the rail once dragged past the fold point and folds there, keeping the width it started from', async () => {
    // Pointer capture is not part of the test DOM.
    HTMLElement.prototype.setPointerCapture = () => undefined
    await renderAt('/dashboard')
    const edge = screen.getByRole('slider', { name: '调整侧栏宽度' })
    const aside = screen.getByRole('complementary', { name: '侧栏' })
    fireEvent.pointerDown(edge, { button: 0, clientX: 240, pointerId: 1 })
    fireEvent.pointerMove(edge, { clientX: 290, pointerId: 1 })
    expect(state()).toBe('展开 290')
    // Beyond the widest it stays at the widest.
    fireEvent.pointerMove(edge, { clientX: 400, pointerId: 1 })
    expect(state()).toBe('展开 320')
    // Back past the narrowest by more than the fold point: the rail shows, the width is kept.
    fireEvent.pointerMove(edge, { clientX: 140, pointerId: 1 })
    expect(aside).toHaveStyle({ width: '64px' })
    expect(state()).toBe('展开 320')
    // Back again before letting go: open as before.
    fireEvent.pointerMove(edge, { clientX: 230, pointerId: 1 })
    expect(aside).toHaveStyle({ width: '230px' })
    fireEvent.pointerMove(edge, { clientX: 120, pointerId: 1 })
    fireEvent.pointerUp(edge, { clientX: 120, pointerId: 1 })
    // Folded, with the width the drag started from for the next unfold.
    expect(state()).toBe('折叠 240')
  })

  it('keeps the width it had when a drag sweeps through the narrowest width on its way to folding', async () => {
    HTMLElement.prototype.setPointerCapture = () => undefined
    await renderAt('/dashboard')
    const edge = screen.getByRole('slider', { name: '调整侧栏宽度' })
    fireEvent.pointerDown(edge, { button: 0, clientX: 240, pointerId: 1 })
    for (const x of [230, 210, 190, 170, 160, 150, 130, 100]) fireEvent.pointerMove(edge, { clientX: x, pointerId: 1 })
    fireEvent.pointerUp(edge, { clientX: 100, pointerId: 1 })
    expect(state()).toBe('折叠 240')
  })

  it('stays open when a drag ends short of the fold point', async () => {
    HTMLElement.prototype.setPointerCapture = () => undefined
    await renderAt('/dashboard')
    const edge = screen.getByRole('slider', { name: '调整侧栏宽度' })
    fireEvent.pointerDown(edge, { button: 0, clientX: 240, pointerId: 1 })
    fireEvent.pointerMove(edge, { clientX: 170, pointerId: 1 })
    fireEvent.pointerUp(edge, { clientX: 170, pointerId: 1 })
    expect(state()).toBe('展开 208')
  })

  it('gives the focus to the toggle when folding removes the width handle that had it', async () => {
    HTMLElement.prototype.setPointerCapture = () => undefined
    await renderAt('/dashboard')
    const edge = screen.getByRole('slider', { name: '调整侧栏宽度' })
    act(() => {
      edge.focus()
    })
    fireEvent.pointerDown(edge, { button: 0, clientX: 240, pointerId: 1 })
    fireEvent.pointerMove(edge, { clientX: 100, pointerId: 1 })
    fireEvent.pointerUp(edge, { clientX: 100, pointerId: 1 })

    expect(state()).toBe('折叠 240')
    expect(screen.getByRole('button', { name: '展开侧栏' })).toHaveFocus()
  })

  it('starts folded when asked, as an icon rail whose product mark unfolds it', async () => {
    await renderAt('/dashboard', true)
    const mark = screen.getByRole('button', { name: '展开侧栏' })
    expect(mark.querySelector('svg')).not.toBeNull()
    await userEvent.click(mark)
    expect(state()).toBe('展开 240')
  })

  it('folds and unfolds from the product mark alone: the foot holds the settings and nothing else', async () => {
    await renderAt('/dashboard')
    const aside = screen.getByRole('complementary', { name: '侧栏' })
    expect(within(aside).getAllByRole('button', { name: /侧栏$/ })).toHaveLength(1)
    // The control is the mark alone, named for what it does; the product's name is the text beside it.
    expect(within(aside).getByRole('button', { name: '收起侧栏' }).querySelector('svg')).not.toBeNull()
    expect(within(aside).getByText('Guard').parentElement).toHaveTextContent('CryptoGuard')
    await userEvent.click(within(aside).getByRole('button', { name: '收起侧栏' }))
    expect(state()).toBe('折叠 240')
  })
})
