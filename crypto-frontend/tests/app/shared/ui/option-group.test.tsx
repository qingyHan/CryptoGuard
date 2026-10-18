import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'

import { OptionGroup } from '@/shared/ui'

const OPTIONS = [
  { value: 'system', label: '跟随系统', description: '当前为深色' },
  { value: 'light', label: '浅色' },
  { value: 'dark', label: '深色', description: '夜间仪表' },
] as const
type Theme = (typeof OPTIONS)[number]['value']

// Not compiled, so every render hands the group new elements with equal props, as a re-rendering parent does.
function Themes({
  value,
  onChange,
  footer,
}: {
  value: Theme
  onChange: (next: Theme) => void
  footer?: string
}): React.JSX.Element {
  'use no memo'
  return (
    <OptionGroup
      legend="主题"
      name="theme"
      value={value}
      options={OPTIONS}
      onChange={onChange}
      {...(footer === undefined ? {} : { footer: <p>{footer}</p> })}
    />
  )
}

describe('OptionGroup', () => {
  it('is a named group of radios with the current value checked', () => {
    render(<Themes value="system" onChange={vi.fn<(next: Theme) => void>()} />)

    expect(screen.getByRole('group', { name: '主题' })).toBeInTheDocument()
    expect(screen.getByRole('radio', { name: /跟随系统/ })).toBeChecked()
    expect(screen.getByRole('radio', { name: '浅色' })).not.toBeChecked()
    expect(screen.getByText('当前为深色')).toBeInTheDocument()
  })

  it('reports the option the user picks, by pointer or with the arrow keys', async () => {
    const user = userEvent.setup()
    const onChange = vi.fn<(next: Theme) => void>()
    const { rerender } = render(<Themes value="system" onChange={onChange} />)

    await user.click(screen.getByRole('radio', { name: '浅色' }))
    expect(onChange).toHaveBeenLastCalledWith('light')

    rerender(<Themes value="light" onChange={onChange} />)
    await user.keyboard('{ArrowRight}')
    expect(onChange).toHaveBeenLastCalledWith('dark')
  })

  it('keeps what it shows across re-renders and shows a footer when given one', () => {
    const onChange = vi.fn<(next: Theme) => void>()
    const { rerender } = render(<Themes value="dark" onChange={onChange} />)
    rerender(<Themes value="dark" onChange={onChange} />)
    expect(screen.getByRole('radio', { name: /^深色/ })).toBeChecked()

    rerender(<Themes value="dark" onChange={onChange} footer="示例 ▲ +1.24%" />)
    expect(screen.getByText('示例 ▲ +1.24%')).toBeInTheDocument()
  })
})
