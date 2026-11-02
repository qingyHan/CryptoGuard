import { render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'

import { ScrollArea } from '@/shared/ui'

/** jsdom lays nothing out: give every element the sizes of content `overflowing` its box, or not. */
function layout(overflowing: boolean): void {
  vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockReturnValue(100)
  vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockReturnValue(overflowing ? 400 : 100)
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(300)
  vi.spyOn(HTMLElement.prototype, 'scrollWidth', 'get').mockReturnValue(300)
}

afterEach(() => {
  vi.restoreAllMocks()
})

describe('ScrollArea', () => {
  it('is a named region that takes focus while its content overflows', () => {
    layout(true)
    render(
      <ScrollArea label="工具返回" className="max-h-40 overflow-auto">
        很长的内容
      </ScrollArea>,
    )
    const region = screen.getByRole('region', { name: '工具返回' })
    expect(region).toHaveAttribute('tabindex', '0')
    expect(region).toHaveClass('max-h-40', 'overflow-auto')
    region.focus()
    expect(region).toHaveFocus()
  })

  it('is plain, and not a tab stop, while its content fits', () => {
    layout(false)
    render(<ScrollArea label="工具返回">短内容</ScrollArea>)
    expect(screen.queryByRole('region')).not.toBeInTheDocument()
    expect(screen.getByText('短内容')).not.toHaveAttribute('tabindex')
  })

  it('keeps preformatted text as such', () => {
    layout(true)
    render(
      <ScrollArea preformatted label="原始数据">
        {'{\n  "a": 1\n}'}
      </ScrollArea>,
    )
    expect(screen.getByRole('region', { name: '原始数据' }).tagName).toBe('PRE')
  })
})
