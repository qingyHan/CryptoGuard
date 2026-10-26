import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import { Markdown } from '@/shared/ui'

describe('Markdown', () => {
  it('renders bold, inline code, lists, code blocks and tables [C-C7-77]', () => {
    const { container } = render(
      <Markdown>
        {'**结论**与 `query_kline`\n\n- 一\n- 二\n\n```\nraw\n```\n\n| 源 | 价 |\n|---|---|\n| okx | 1 |'}
      </Markdown>,
    )
    expect(container.querySelector('strong')).toHaveTextContent('结论')
    expect(container.querySelector('p code')).toHaveTextContent('query_kline')
    expect(screen.getAllByRole('listitem')).toHaveLength(2)
    expect(container.querySelector('pre')).toHaveTextContent('raw')
    expect(screen.getByRole('table')).toHaveTextContent('okx')
  })

  it('renders no raw HTML: a script or an image with a handler produces no element [C-C7-78] [A-R7-33]', () => {
    const { container } = render(
      <Markdown>{'前<script>alert(1)</script>后 <img src=x onerror="alert(1)"> <b onclick="x()">粗</b>'}</Markdown>,
    )
    expect(container.querySelector('script, img, b, [onerror], [onclick]')).toBeNull()
  })

  it('opens links in a new tab without handing it this page [C-C7-79] [A-R7-33]', () => {
    render(<Markdown>{'见 [行情](https://example.org/a) 与 https://example.org/b'}</Markdown>)
    for (const link of screen.getAllByRole('link')) {
      expect(link).toHaveAttribute('target', '_blank')
      expect(link).toHaveAttribute('rel', 'noopener noreferrer')
    }
    expect(screen.getAllByRole('link')).toHaveLength(2)
  })

  it('does not load images: an image becomes a link the reader may follow', () => {
    const { container } = render(<Markdown>{'![盘口快照](https://tracker.example.org/p.png) ![](  )'}</Markdown>)
    expect(container.querySelector('img')).toBeNull()
    expect(screen.getByRole('link', { name: '图片：盘口快照（外部链接）' })).toHaveAttribute(
      'href',
      'https://tracker.example.org/p.png',
    )
  })

  it('drops a javascript: link target', () => {
    render(<Markdown>{'[点我](javascript:alert(1))'}</Markdown>)
    expect(screen.getByText('点我').closest('a')?.getAttribute('href') ?? '').not.toMatch(/^javascript:/i)
  })

  it('links only to http and https: a mailto or irc target is not a link', () => {
    render(
      <Markdown>{'[写信](mailto:a@example.test) [聊天](irc://example.test) [网页](https://example.test)'}</Markdown>,
    )
    expect(screen.getByText('写信').closest('a')?.getAttribute('href') ?? '').toBe('')
    expect(screen.getByText('聊天').closest('a')?.getAttribute('href') ?? '').toBe('')
    expect(screen.getByRole('link', { name: '网页' })).toHaveAttribute('href', 'https://example.test')
  })
})
