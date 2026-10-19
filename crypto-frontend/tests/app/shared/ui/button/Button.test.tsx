import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createRef } from 'react'
import { describe, expect, it, vi } from 'vitest'

import { Button } from '@/shared/ui/button/Button'

describe('Button', () => {
  it('is a plain button by default, so it never submits a surrounding form by accident', async () => {
    const onSubmit = vi.fn<() => void>()
    render(
      <form
        onSubmit={(event) => {
          event.preventDefault()
          onSubmit()
        }}
      >
        <Button>刷新</Button>
      </form>,
    )
    await userEvent.click(screen.getByRole('button', { name: '刷新' }))
    expect(screen.getByRole('button', { name: '刷新' })).toHaveAttribute('type', 'button')
    expect(onSubmit).not.toHaveBeenCalled()
  })

  it('submits when asked to', async () => {
    const onSubmit = vi.fn<() => void>()
    render(
      <form
        onSubmit={(event) => {
          event.preventDefault()
          onSubmit()
        }}
      >
        <Button type="submit">登录</Button>
      </form>,
    )
    await userEvent.click(screen.getByRole('button', { name: '登录' }))
    expect(onSubmit).toHaveBeenCalledTimes(1)
  })

  it('can be operated from the keyboard with Enter and Space', async () => {
    const onClick = vi.fn<() => void>()
    render(<Button onClick={onClick}>确认</Button>)
    await userEvent.tab()
    expect(screen.getByRole('button', { name: '确认' })).toHaveFocus()
    await userEvent.keyboard('{Enter}')
    await userEvent.keyboard(' ')
    expect(onClick).toHaveBeenCalledTimes(2)
  })

  it('ignores activation and leaves the tab order while disabled', async () => {
    const onClick = vi.fn<() => void>()
    render(
      <>
        <Button disabled onClick={onClick}>
          释放
        </Button>
        <Button>下一个</Button>
      </>,
    )
    await userEvent.click(screen.getByRole('button', { name: '释放' }))
    await userEvent.tab()
    expect(onClick).not.toHaveBeenCalled()
    expect(screen.getByRole('button', { name: '释放' })).toBeDisabled()
    expect(screen.getByRole('button', { name: '下一个' })).toHaveFocus()
  })

  it('exposes the underlying element through ref', () => {
    const ref = createRef<HTMLButtonElement>()
    render(<Button ref={ref}>聚焦</Button>)
    expect(ref.current).toBe(screen.getByRole('button', { name: '聚焦' }))
  })

  it.each([
    ['primary', 'md', ['bg-accent', 'text-on-accent', 'h-9']],
    ['secondary', 'sm', ['border-rule-strong', 'bg-ink-1', 'h-7']],
    ['ghost', 'md', ['text-text-2', 'h-9']],
  ] as const)('styles the %s variant at size %s with design tokens only', (variant, size, classes) => {
    render(
      <Button variant={variant} size={size}>
        操作
      </Button>,
    )
    expect(screen.getByRole('button', { name: '操作' })).toHaveClass(...classes)
  })

  // A caller adds layout only; the button's own look is not overridden (04 §9).
  it('adds a caller layout class alongside its own classes', () => {
    render(<Button className="w-full">整行按钮</Button>)
    const button = screen.getByRole('button', { name: '整行按钮' })
    expect(button).toHaveClass('w-full')
    expect(button).toHaveClass('h-9')
    expect(button).toHaveClass('px-4')
  })
})
