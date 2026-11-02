import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createRef, StrictMode } from 'react'
import { describe, expect, it } from 'vitest'

import { PasswordField, TextField } from '@/shared/ui'

function describedBy(element: HTMLElement): string {
  const ids = element.getAttribute('aria-describedby') ?? ''
  return ids
    .split(' ')
    .filter((id) => id !== '')
    .map((id) => document.getElementById(id)?.textContent ?? '')
    .join(' ')
}

describe('TextField', () => {
  it('labels its input', () => {
    render(<TextField label="用户名" autoComplete="username" />)

    const input = screen.getByRole('textbox', { name: '用户名' })
    expect(input).toHaveAttribute('autocomplete', 'username')
    expect(screen.getByText('用户名')).toHaveAttribute('for', input.id)
  })

  it('is neither invalid nor described while there is no error', () => {
    render(<TextField label="用户名" />)

    const input = screen.getByRole('textbox', { name: '用户名' })
    expect(input).not.toBeInvalid()
    expect(input).not.toHaveAttribute('aria-describedby')
  })

  it('marks the input invalid and ties the error to it', () => {
    render(<TextField label="用户名" error="请输入用户名" />)

    const input = screen.getByRole('textbox', { name: '用户名' })
    expect(input).toHaveAttribute('aria-invalid', 'true')
    expect(describedBy(input)).toBe('请输入用户名')
    expect(input).toHaveAccessibleDescription('请输入用户名')
  })

  it('follows changes to its error, label and class', () => {
    const { rerender } = render(<TextField label="用户名" />)

    rerender(<TextField label="用户名" error="请输入用户名" className="mt-2" />)
    let input = screen.getByRole('textbox', { name: '用户名' })
    expect(describedBy(input)).toBe('请输入用户名')
    expect(input).toHaveClass('mt-2')

    rerender(<TextField label="账号" error="账号不存在" className="mt-4" />)
    input = screen.getByRole('textbox', { name: '账号' })
    expect(describedBy(input)).toBe('账号不存在')
    expect(input).toHaveClass('mt-4')
    expect(input).not.toHaveClass('mt-2')
    expect(screen.queryByText('用户名')).not.toBeInTheDocument()

    rerender(<TextField label="账号" />)
    input = screen.getByRole('textbox', { name: '账号' })
    expect(input).not.toBeInvalid()
    expect(input).not.toHaveAttribute('aria-describedby')
    expect(screen.queryByText('账号不存在')).not.toBeInTheDocument()
  })

  it("appends a caller's layout class after its own classes and keeps them", () => {
    render(<TextField label="用户名" />)
    const own = [...screen.getByRole('textbox', { name: '用户名' }).classList]
    render(<TextField label="备注" className="mt-2" />)

    const input = screen.getByRole('textbox', { name: '备注' })
    expect(own.length).toBeGreaterThan(0)
    expect([...input.classList]).toEqual([...own, 'mt-2'])
  })

  it('forwards its ref to the input', () => {
    const ref = createRef<HTMLInputElement>()
    render(<TextField label="用户名" ref={ref} />)

    expect(ref.current).toBe(screen.getByRole('textbox', { name: '用户名' }))
  })
})

describe('PasswordField', () => {
  it('labels a password input and ties its error to it', () => {
    render(<PasswordField label="密码" error="请输入密码" autoComplete="current-password" />)

    const input = screen.getByLabelText('密码')
    expect(input).toHaveAttribute('type', 'password')
    expect(input).toHaveAttribute('autocomplete', 'current-password')
    expect(input).toHaveAttribute('aria-invalid', 'true')
    expect(describedBy(input)).toBe('请输入密码')
  })

  it('reveals the password with a toggle that keeps its name and changes its icon', async () => {
    const user = userEvent.setup()
    render(<PasswordField label="密码" />)
    const toggle = screen.getByRole('button', { name: '显示密码' })
    const pathsBefore = toggle.querySelectorAll('svg path').length

    await user.click(toggle)

    expect(screen.getByLabelText('密码')).toHaveAttribute('type', 'text')
    expect(toggle).toHaveAttribute('aria-pressed', 'true')
    expect(screen.getByRole('button', { name: '显示密码' })).toBe(toggle)
    expect(toggle.querySelectorAll('svg path')).toHaveLength(pathsBefore + 1)

    await user.click(toggle)

    expect(screen.getByLabelText('密码')).toHaveAttribute('type', 'password')
    expect(toggle).toHaveAttribute('aria-pressed', 'false')
    expect(toggle.querySelectorAll('svg path')).toHaveLength(pathsBefore)
  })

  it('follows changes to its error, label and class', () => {
    const { rerender } = render(<PasswordField label="密码" />)

    rerender(<PasswordField label="密码" error="请输入密码" className="mt-2" />)
    expect(describedBy(screen.getByLabelText('密码'))).toBe('请输入密码')
    expect(screen.getByLabelText('密码')).toHaveClass('mt-2')

    rerender(<PasswordField label="新密码" className="mt-4" />)
    const input = screen.getByLabelText('新密码')
    expect(input).not.toBeInvalid()
    expect(input).not.toHaveAttribute('aria-describedby')
    expect(input).toHaveClass('mt-4')
    expect(input).not.toHaveClass('mt-2')
  })

  it("appends a caller's layout class after its own classes and keeps them", () => {
    render(<PasswordField label="密码" />)
    const own = [...screen.getByLabelText('密码').classList]
    render(<PasswordField label="确认密码" className="mt-2" />)

    expect([...screen.getByLabelText('确认密码').classList]).toEqual([...own, 'mt-2'])
  })

  it('forwards its ref to the input', () => {
    const ref = createRef<HTMLInputElement>()
    render(<PasswordField label="密码" ref={ref} />)

    expect(ref.current).toBe(screen.getByLabelText('密码'))
  })
})

describe('re-rendering with unchanged props', () => {
  it('keeps a TextField with an error and a class exactly as it was', () => {
    const { rerender } = render(<TextField label="用户名" error="请输入用户名" className="mt-2" />)
    const before = screen.getByRole('textbox', { name: '用户名' })
    const describedIds = before.getAttribute('aria-describedby')
    const classes = [...before.classList]

    rerender(<TextField label="用户名" error="请输入用户名" className="mt-2" />)

    const after = screen.getByRole('textbox', { name: '用户名' })
    expect(after).toBe(before)
    expect(screen.getByText('用户名')).toHaveAttribute('for', after.id)
    expect(after).toHaveAttribute('aria-invalid', 'true')
    expect(after.getAttribute('aria-describedby')).toBe(describedIds)
    expect(describedBy(after)).toBe('请输入用户名')
    expect([...after.classList]).toEqual(classes)
  })

  it('keeps a TextField without an error or a class exactly as it was', async () => {
    const user = userEvent.setup()
    const { rerender } = render(<TextField label="用户名" />)
    const before = screen.getByRole('textbox', { name: '用户名' })
    await user.type(before, 'analyst')
    const classes = [...before.classList]

    rerender(<TextField label="用户名" />)

    const after = screen.getByRole('textbox', { name: '用户名' })
    expect(after).toBe(before)
    expect(after).toHaveValue('analyst')
    expect(after).not.toBeInvalid()
    expect(after).not.toHaveAttribute('aria-describedby')
    expect([...after.classList]).toEqual(classes)
  })

  it('keeps a revealed PasswordField revealed when its parent re-renders', async () => {
    const user = userEvent.setup()
    const { rerender } = render(<PasswordField label="密码" error="请输入密码" className="mt-2" />)
    const toggle = screen.getByRole('button', { name: '显示密码' })
    const hiddenPaths = toggle.querySelectorAll('svg path').length
    await user.click(toggle)

    rerender(<PasswordField label="密码" error="请输入密码" className="mt-2" />)

    const input = screen.getByLabelText('密码')
    expect(input).toHaveAttribute('type', 'text')
    expect(screen.getByRole('button', { name: '显示密码' })).toBe(toggle)
    expect(toggle).toHaveAttribute('aria-pressed', 'true')
    expect(toggle.querySelectorAll('svg path')).toHaveLength(hiddenPaths + 1)
    expect(describedBy(input)).toBe('请输入密码')
    expect(input).toHaveClass('mt-2')
  })

  it('keeps a hidden PasswordField hidden when its parent re-renders', async () => {
    const user = userEvent.setup()
    const { rerender } = render(<PasswordField label="密码" />)
    const toggle = screen.getByRole('button', { name: '显示密码' })
    const hiddenPaths = toggle.querySelectorAll('svg path').length
    await user.type(screen.getByLabelText('密码'), 's3cret')

    rerender(<PasswordField label="密码" />)

    const input = screen.getByLabelText('密码')
    expect(input).toHaveAttribute('type', 'password')
    expect(input).toHaveValue('s3cret')
    expect(input).not.toBeInvalid()
    expect(input).not.toHaveAttribute('aria-describedby')
    expect(toggle).toHaveAttribute('aria-pressed', 'false')
    expect(toggle.querySelectorAll('svg path')).toHaveLength(hiddenPaths)
  })

  // The app renders under StrictMode (app/main.tsx), which renders every component twice in development.
  it('behaves the same under StrictMode, as the app renders it', async () => {
    const user = userEvent.setup()
    const { rerender } = render(
      <>
        <TextField label="用户名" error="请输入用户名" className="mt-2" />
        <PasswordField label="密码" />
      </>,
      { wrapper: StrictMode },
    )
    const toggle = screen.getByRole('button', { name: '显示密码' })
    const hiddenPaths = toggle.querySelectorAll('svg path').length
    await user.click(toggle)

    rerender(
      <>
        <TextField label="用户名" error="请输入用户名" className="mt-2" />
        <PasswordField label="密码" />
      </>,
    )

    const username = screen.getByRole('textbox', { name: '用户名' })
    expect(describedBy(username)).toBe('请输入用户名')
    expect(username).toHaveClass('mt-2')
    expect(screen.getByLabelText('密码')).toHaveAttribute('type', 'text')
    expect(toggle).toHaveAttribute('aria-pressed', 'true')
    expect(toggle.querySelectorAll('svg path')).toHaveLength(hiddenPaths + 1)

    await user.click(toggle)

    expect(screen.getByLabelText('密码')).toHaveAttribute('type', 'password')
    expect(toggle).toHaveAttribute('aria-pressed', 'false')
    expect(toggle.querySelectorAll('svg path')).toHaveLength(hiddenPaths)
  })
})
