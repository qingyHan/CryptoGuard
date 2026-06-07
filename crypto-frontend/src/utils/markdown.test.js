import { describe, it, expect } from 'vitest'
import { renderMarkdown } from './markdown'

// 注：测试环境为 happy-dom，其 HTML 解析器在 DOMPurify 重解析时会剥离 block 级包裹标签
// （h3/ul/pre/table，甚至 p）——真实浏览器不会，DOMPurify 默认白名单包含这些标签。
// 因此这里只断言「环境无关」的不变量：内容存活、行内标签存活、原始 HTML 被中和。
// block 级渲染由生产浏览器保证（见 ChatPanel 视觉验证），不在此沙箱内断言。
describe('renderMarkdown', () => {
  it('returns empty string for falsy input', () => {
    expect(renderMarkdown('')).toBe('')
    expect(renderMarkdown(null)).toBe('')
    expect(renderMarkdown(undefined)).toBe('')
  })

  it('renders bold and inline code, preserving content', () => {
    const html = renderMarkdown('### 标题\n\n**重点** 与 `code`')
    expect(html).toContain('标题')
    expect(html).toContain('<strong>重点</strong>')
    expect(html).toContain('<code>code</code>')
  })

  it('renders list items (旧手写正则不支持有序列表)', () => {
    const ul = renderMarkdown('- a\n- b')
    expect(ul).toContain('<li>a</li>')
    expect(ul).toContain('<li>b</li>')
    const ol = renderMarkdown('1. first\n2. second')
    expect(ol).toContain('<li>first</li>')
    expect(ol).toContain('<li>second</li>')
  })

  it('renders fenced multi-line code content', () => {
    const html = renderMarkdown('```\nline1\nline2\n```')
    expect(html).toContain('<code>')
    expect(html).toContain('line1')
    expect(html).toContain('line2')
  })

  it('renders table cells', () => {
    const html = renderMarkdown('| a | b |\n| - | - |\n| 1 | 2 |')
    expect(html).toContain('<th>a</th>')
    expect(html).toContain('<td>1</td>')
  })

  it('neutralizes raw HTML — no live script/img tags (XSS 消杀)', () => {
    const html = renderMarkdown('hello <script>alert(1)</script> <img src=x onerror=alert(2)>')
    // markdown-it html:false 转义源码内 HTML，DOMPurify 二次兜底 → 不产出可执行标签
    expect(html).not.toContain('<script>')
    expect(html).not.toContain('<img')
    expect(html).toContain('hello')
  })

  it('marks external links with target=_blank rel=noopener', () => {
    const html = renderMarkdown('[x](https://example.com)')
    expect(html).toContain('target="_blank"')
    expect(html).toContain('rel="noopener noreferrer"')
  })
})
