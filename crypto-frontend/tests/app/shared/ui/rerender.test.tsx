import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'

import {
  Avatar,
  Badge,
  BrandMark,
  Kbd,
  Menu,
  MenuContent,
  MenuHeader,
  MenuItem,
  MenuSeparator,
  MenuTrigger,
  PageHeader,
  preloadDialogs,
} from '@/shared/ui'

// The React Compiler memoises each component's output; these tests show that a re-render with the
// same props keeps what is on screen and one with new props updates it.
describe('re-rendering', () => {
  it('Avatar follows a new name', () => {
    const { container, rerender } = render(<Avatar name="analyst" />)
    rerender(<Avatar name="analyst" />)
    expect(container).toHaveTextContent('A')
    rerender(<Avatar name="operator" size="sm" className="ml-2" />)
    expect(container).toHaveTextContent('O')
  })

  it('Badge, Kbd and BrandMark follow new content', () => {
    const { rerender } = render(
      <>
        <Badge>运维</Badge>
        <Kbd>K</Kbd>
        <BrandMark />
      </>,
    )
    rerender(
      <>
        <Badge>运维</Badge>
        <Kbd>K</Kbd>
        <BrandMark />
      </>,
    )
    expect(screen.getByText('运维')).toBeInTheDocument()
    rerender(
      <>
        <Badge>管理员</Badge>
        <Kbd>Enter</Kbd>
        <BrandMark size="sm" />
      </>,
    )
    expect(screen.getByText('管理员')).toBeInTheDocument()
    expect(screen.getByText('Enter')).toBeInTheDocument()
  })

  it('PageHeader follows a new title, question and actions', () => {
    const { rerender } = render(<PageHeader title="设置" question="你的账户。" />)
    rerender(<PageHeader title="设置" question="你的账户。" />)
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
    rerender(
      <PageHeader title="预警管理" question="哪些预警需要我处理？" actions={<button type="button">刷新</button>} />,
    )
    expect(screen.getByRole('heading', { name: '预警管理' })).toBeInTheDocument()
    expect(screen.getByText('哪些预警需要我处理？')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '刷新' })).toBeInTheDocument()
  })
})

describe('Menu', () => {
  const ICON = <svg aria-hidden="true" />

  // Not compiled, so every render hands the menu parts new elements with equal props, as a parent
  // that re-renders for its own reasons does.
  function AccountMenu({ name, onPick }: { name: string; onPick: () => void }): React.JSX.Element {
    'use no memo'
    return (
      <Menu>
        <MenuTrigger label={`账户：${name}`}>{name}</MenuTrigger>
        <MenuContent align="end" side="bottom">
          <MenuHeader>{name}</MenuHeader>
          <MenuSeparator />
          <MenuItem icon={ICON} onClick={onPick}>
            账户与设置
          </MenuItem>
          <MenuItem onClick={onPick}>退出登录…</MenuItem>
        </MenuContent>
      </Menu>
    )
  }

  it('opens from its named trigger, lists its items and runs the chosen one', async () => {
    const user = userEvent.setup()
    const onPick = vi.fn<() => void>()
    const { rerender } = render(<AccountMenu name="值守分析员" onPick={onPick} />)
    rerender(<AccountMenu name="值守分析员" onPick={onPick} />)

    await user.click(screen.getByRole('button', { name: '账户：值守分析员' }))
    const menu = await screen.findByRole('menu')
    expect(
      within(menu)
        .getAllByRole('menuitem')
        .map((item) => item.textContent),
    ).toEqual(['账户与设置', '退出登录…'])
    rerender(<AccountMenu name="值守分析员" onPick={onPick} />)
    expect(within(menu).getByText('值守分析员')).toBeInTheDocument()
    await user.click(within(menu).getByRole('menuitem', { name: '账户与设置' }))
    expect(onPick).toHaveBeenCalledOnce()

    rerender(<AccountMenu name="运维值班" onPick={onPick} />)
    expect(screen.getByRole('button', { name: '账户：运维值班' })).toBeInTheDocument()
  })

  it('moves between items with the arrow keys', async () => {
    const user = userEvent.setup()
    render(<AccountMenu name="值守分析员" onPick={vi.fn<() => void>()} />)

    screen.getByRole('button', { name: '账户：值守分析员' }).focus()
    await user.keyboard('{Enter}')
    const menu = await screen.findByRole('menu')
    await user.keyboard('{ArrowDown}')
    await vi.waitFor(() => {
      expect(within(menu).getByRole('menuitem', { name: '退出登录…' })).toHaveFocus()
    })
  })
})

describe('preloadDialogs', () => {
  it('can be called before any dialog opens', () => {
    expect(() => {
      preloadDialogs()
    }).not.toThrow()
  })
})
