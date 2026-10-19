import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeAll, describe, expect, it, vi } from 'vitest'

import { Avatar, Badge, BrandMark, ConfirmDialog, Dialog, IconButton, Kbd, PageHeader } from '@/shared/ui'

// Dialogs load their implementation on first open; load it once up front so the first test does not
// pay for transforming Base UI inside its own time budget.
beforeAll(async () => {
  await import('@/shared/ui/dialog/dialog-impl')
}, 30_000)

describe('IconButton', () => {
  it('is a button named by its label, whatever icon it shows', async () => {
    const onClick = vi.fn<() => void>()
    render(
      <IconButton label="打开导航" onClick={onClick}>
        <svg aria-hidden="true" />
      </IconButton>,
    )

    const button = screen.getByRole('button', { name: '打开导航' })
    expect(button).toHaveAttribute('type', 'button')
    await userEvent.click(button)
    expect(onClick).toHaveBeenCalledOnce()
  })

  it('takes a caller’s layout class next to its own', () => {
    render(
      <IconButton label="固定导航" variant="secondary" size="sm" className="ml-auto">
        <svg aria-hidden="true" />
      </IconButton>,
    )

    expect(screen.getByRole('button', { name: '固定导航' })).toHaveClass('size-7', 'ml-auto')
  })
})

/** The solid colour an avatar for `person` is drawn on. */
const fillOf = (person: string): string | undefined =>
  [...(render(<Avatar name={person} />).container.firstElementChild?.classList ?? [])].find((token) =>
    token.startsWith('bg-'),
  )

describe('Avatar', () => {
  it('draws the first character of the name and hides itself from assistive technology', () => {
    const { container } = render(<Avatar name=" analyst" />)

    expect(container.firstElementChild).toHaveTextContent('A')
    expect(container.firstElementChild).toHaveAttribute('aria-hidden', 'true')
  })

  it('keeps a character outside the basic plane whole', () => {
    const { container } = render(<Avatar name="𠀋田" size="lg" />)

    expect(container.firstElementChild?.textContent).toBe('𠀋')
  })

  it('gives one person the same solid colour every time, and different people different colours', () => {
    expect(fillOf('值守分析员')).toBe(fillOf('值守分析员'))
    expect(new Set(['analyst', 'ops', 'admin', '值守分析员', 'guest'].map(fillOf)).size).toBeGreaterThan(1)
  })

  it('draws nothing for an empty name', () => {
    const { container } = render(<Avatar name="  " size="sm" />)

    expect(container.firstElementChild?.textContent).toBe('')
  })
})

describe('labels and marks', () => {
  it('render their content', () => {
    render(
      <>
        <Badge>管理员</Badge>
        <Kbd>Ctrl</Kbd>
        <PageHeader title="设置" actions={<button type="button">刷新</button>} />
      </>,
    )

    expect(screen.getByText('管理员')).toBeInTheDocument()
    expect(screen.getByText('Ctrl').tagName).toBe('KBD')
    expect(screen.getByRole('heading', { name: '设置', level: 1 })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '刷新' })).toBeInTheDocument()
  })

  it('drops the spokes and ring from the brand mark at the smallest size, keeping the reading', () => {
    const { container } = render(<BrandMark size="xs" />)

    expect(container.querySelectorAll('line')).toHaveLength(0)
    expect(container.querySelector('circle')).toBeNull()
    expect(container.querySelectorAll('path').length).toBeGreaterThan(0)
  })

  it('keeps the brand mark decorative', () => {
    const { container } = render(<BrandMark size="lg" />)

    expect(container.querySelector('svg')).toHaveAttribute('aria-hidden', 'true')
  })
})

describe('Dialog', () => {
  it('renders nothing, and loads nothing, until it first opens', () => {
    const { container } = render(
      <Dialog open={false} onOpenChange={vi.fn<(open: boolean) => void>()} title="导航">
        <p>内容</p>
      </Dialog>,
    )

    expect(container).toBeEmptyDOMElement()
  })

  it('shows its title as the heading and closes on Escape', async () => {
    const onOpenChange = vi.fn<(open: boolean) => void>()
    render(
      <Dialog open onOpenChange={onOpenChange} title="切换交易对">
        <p>内容</p>
      </Dialog>,
    )

    const dialog = await screen.findByRole('dialog', { name: '切换交易对' })
    expect(screen.getByRole('heading', { name: '切换交易对' })).toBeInTheDocument()
    expect(dialog).toHaveTextContent('内容')
    await userEvent.keyboard('{Escape}')
    expect(onOpenChange).toHaveBeenCalledWith(false)
  })
})

describe('ConfirmDialog', () => {
  it('says what happens, starts on cancel, and confirms only on the named action', async () => {
    const onConfirm = vi.fn<() => void>()
    const onOpenChange = vi.fn<(open: boolean) => void>()
    render(
      <ConfirmDialog
        open
        onOpenChange={onOpenChange}
        title="释放人工接管"
        description="采集器将恢复自动处置。"
        confirmLabel="释放人工接管"
        onConfirm={onConfirm}
      />,
    )

    const dialog = await screen.findByRole('alertdialog', { name: '释放人工接管' })
    expect(dialog).toHaveTextContent('采集器将恢复自动处置。')
    await vi.waitFor(() => expect(screen.getByRole('button', { name: '取消' })).toHaveFocus())
    await userEvent.click(screen.getByRole('button', { name: '释放人工接管' }))
    expect(onConfirm).toHaveBeenCalledOnce()
    await userEvent.click(screen.getByRole('button', { name: '取消' }))
    expect(onOpenChange).toHaveBeenCalledWith(false)
  })

  it('disables the action while it runs and says so', async () => {
    render(
      <ConfirmDialog
        open
        onOpenChange={vi.fn<(open: boolean) => void>()}
        title="退出登录"
        description="其他标签页也会一并退出。"
        confirmLabel="退出登录"
        pending
        pendingLabel="正在退出…"
        onConfirm={vi.fn<() => void>()}
      />,
    )

    expect(await screen.findByRole('button', { name: '正在退出…' })).toBeDisabled()
  })
})
