import { act, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http } from 'msw'
import { beforeAll, describe, expect, it, vi } from 'vitest'

import type { SampleName } from '@test/fixtures/samples'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'
import { renderRoute } from '@test/render-route'
import { reportFrontendError } from '@/shared/lib/telemetry'

// The shell and the settings page are lazy chunks; load them once up front so the first test does not
// pay for transforming them inside its own time budget.
beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/app/shell/AccountMenu'), import('@/pages/settings')])
}, 30_000)

interface Answers {
  renewal: Extract<SampleName, `auth/refresh.${string}`>
  me?: 'auth/me.ok' | 'auth/me.failed'
  ai?: SampleName[]
  consoles?: SampleName[]
}

/** The answer for the `index`-th read: the last one repeats. */
const next = (answers: SampleName[], index: number): SampleName =>
  answers[Math.min(index, answers.length - 1)] ?? 'admin/forbidden'

/** Serves the shell and the settings reads; successive reads take the next answer in each list. */
function serve({ renewal, me = 'auth/me.ok', ai = ['admin/ai.ready'], consoles = ['admin/consoles.ok'] }: Answers) {
  const calls = { ai: 0, consoles: 0 }
  server.use(
    http.post('/api/auth/refresh', () => respondWith(renewal)),
    http.get('/api/auth/me', () => respondWith(me)),
    http.get('/api/market/price', () => respondWith('market/price.btc')),
    http.get('/api/alerts/unread/count', () => respondWith('alerts/unread-count.ok')),
    http.get('/api/admin/settings/ai', () => respondWith(next(ai, (calls.ai += 1) - 1))),
    http.get('/api/admin/system/consoles', () => respondWith(next(consoles, (calls.consoles += 1) - 1))),
  )
  return calls
}

async function settingsShown(): Promise<void> {
  await screen.findByRole('heading', { name: '设置', level: 1 })
}

describe('settings · who sees what', () => {
  it('shows a user the account and appearance only, and reads nothing administrative [A-T7-01] [A-T7-02]', async () => {
    const calls = serve({ renewal: 'auth/refresh.ok' })
    await renderRoute({ history: ['/settings'] })
    await settingsShown()

    const index = screen.getByRole('navigation', { name: '设置分区' })
    expect(
      within(index)
        .getAllByRole('link')
        .map((link) => link.textContent),
    ).toEqual(['账户', '外观', '诊断'])
    expect(screen.queryByRole('region', { name: 'AI 与模型' })).not.toBeInTheDocument()
    expect(screen.queryByRole('region', { name: '系统控制台' })).not.toBeInTheDocument()
    expect(calls).toEqual({ ai: 0, consoles: 0 })
  })

  it('shows an operator the consoles but not the model configuration [A-T7-01] [A-T7-02]', async () => {
    const calls = serve({ renewal: 'auth/refresh.ops' })
    await renderRoute({ history: ['/settings'] })

    expect(await screen.findByRole('region', { name: '系统控制台' })).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: 'AI 与模型' })).not.toBeInTheDocument()
    expect(calls.ai).toBe(0)
  })

  it('says why the administrative areas are missing when the identity cannot be confirmed', async () => {
    serve({ renewal: 'auth/refresh.ok', me: 'auth/me.failed' })
    // A renewal without its user makes the shell ask /auth/me, which fails here.
    server.use(
      http.post('/api/auth/refresh', () =>
        Response.json({
          code: 200,
          message: 'Success',
          data: { accessToken: 'refreshed-token-for-analyst', tokenType: 'Bearer', expiresIn: 86_400_000 },
        }),
      ),
    )
    await renderRoute({ history: ['/settings'] })

    expect(await screen.findByText(/无法确认身份，管理分区/)).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: '系统控制台' })).not.toBeInTheDocument()
  })
})

describe('settings · AI 与模型', () => {
  it('shows the state, the read-only facts and each provider, with when it was read [A-T7-01] [A-T7-05]', async () => {
    serve({ renewal: 'auth/refresh.admin' })
    await renderRoute({ history: ['/settings'] })

    const section = await screen.findByRole('region', { name: 'AI 与模型' })
    expect(await within(section).findByText('配置齐备，尚未验证连接')).toBeInTheDocument()
    expect(within(section).getByText('进程启动配置 · 只读')).toBeInTheDocument()
    expect(within(section).getAllByText('未验证')).toHaveLength(2)
    expect(within(section).getByText('30 秒')).toBeInTheDocument()
    expect(within(section).getByText('2 次')).toBeInTheDocument()
    expect(within(section).getByText('主模型')).toBeInTheDocument()
    expect(within(section).getByText('备用模型')).toBeInTheDocument()
    expect(within(section).getByText('未配置')).toBeInTheDocument()
    expect(within(section).getByText(/读取于/)).toBeInTheDocument()
    expect(within(section).getByText(/刷新只读取配置，不调用模型/)).toBeInTheDocument()
  })

  it('says the environment forces models off [A-T7-05]', async () => {
    serve({ renewal: 'auth/refresh.admin', ai: ['admin/ai.forced-off'] })
    await renderRoute({ history: ['/settings'] })

    const section = await screen.findByRole('region', { name: 'AI 与模型' })
    expect(await within(section).findByText('环境强制禁用模型调用')).toBeInTheDocument()
  })

  it('cannot tell when the sidecar is off, rather than calling the configuration incomplete [A-T7-07] [A-T7-12→M69]', async () => {
    serve({ renewal: 'auth/refresh.admin', ai: ['admin/ai.sidecar-off'] })
    await renderRoute({ history: ['/settings'] })

    const section = await screen.findByRole('region', { name: 'AI 与模型' })
    expect(await within(section).findByRole('alert')).toHaveTextContent(
      '配置状态暂不可用，请稍后刷新；当前无法判断模型配置。',
    )
    expect(within(section).queryByText('模型配置不完整')).not.toBeInTheDocument()
  })

  it('drops the last reading on refresh, so a refused refresh shows no stale configuration, and recovers [A-T7-06]', async () => {
    const user = userEvent.setup()
    const calls = serve({ renewal: 'auth/refresh.admin', ai: ['admin/ai.ready', 'admin/forbidden', 'admin/ai.ready'] })
    await renderRoute({ history: ['/settings'] })
    const section = await screen.findByRole('region', { name: 'AI 与模型' })
    await within(section).findByText('配置齐备，尚未验证连接')

    await user.click(within(section).getByRole('button', { name: '刷新状态' }))

    expect(await within(section).findByRole('alert')).toHaveTextContent('无权读取模型配置，请重新确认账户权限。')
    expect(within(section).queryByText('配置齐备，尚未验证连接')).not.toBeInTheDocument()

    await user.click(within(section).getByRole('button', { name: '刷新状态' }))
    expect(await within(section).findByText('配置齐备，尚未验证连接')).toBeInTheDocument()
    expect(within(section).queryByRole('alert')).not.toBeInTheDocument()
    expect(calls.ai).toBe(3)
  })
})

describe('settings · 系统控制台', () => {
  it('lists the three consoles with their state, check time and a safe link only where one is configured [A-T7-08]', async () => {
    serve({ renewal: 'auth/refresh.ops' })
    await renderRoute({ history: ['/settings'] })

    const list = await screen.findByRole('list', { name: '控制台目录' })
    const [flink, grafana, prometheus] = within(list).getAllByRole('listitem')
    expect(flink).toHaveTextContent('Flink Web UI')
    expect(flink).toHaveTextContent('必需 Flink 作业检查')
    expect(flink).toHaveTextContent('必需作业运行中')
    expect(flink?.querySelector('time')).toHaveAttribute('datetime', new Date(1_760_753_100_000).toISOString())
    const link = within(flink ?? list).getByRole('link', { name: '打开 Flink Web UI（新标签页）' })
    expect(link).toHaveAttribute('href', 'https://flink.example.com/')
    expect(link).toHaveAttribute('target', '_blank')
    expect(link).toHaveAttribute('rel', 'noopener noreferrer')

    expect(grafana).toHaveTextContent('未接入健康探针')
    expect(grafana).toHaveTextContent('未确认')
    expect(grafana).toHaveTextContent('入口未配置')
    expect(prometheus).toHaveTextContent('入口配置无效')
    expect(within(list).getAllByRole('link')).toHaveLength(1)
  })

  it('clears the directory when a refresh is refused, and brings it back on the next one [A-T7-09]', async () => {
    const user = userEvent.setup()
    serve({ renewal: 'auth/refresh.ops', consoles: ['admin/consoles.ok', 'admin/forbidden', 'admin/consoles.ok'] })
    await renderRoute({ history: ['/settings'] })
    const section = await screen.findByRole('region', { name: '系统控制台' })
    await within(section).findByRole('list', { name: '控制台目录' })

    await user.click(within(section).getByRole('button', { name: '刷新目录' }))
    expect(await within(section).findByRole('alert')).toHaveTextContent('无权读取系统目录，请确认账户权限。')
    expect(within(section).queryByRole('link')).not.toBeInTheDocument()

    await user.click(within(section).getByRole('button', { name: '刷新目录' }))
    expect(await within(section).findByRole('list', { name: '控制台目录' })).toBeInTheDocument()
  })

  it('reports a directory that cannot be read now [A-T7-02] [A-T7-16→M69]', async () => {
    serve({ renewal: 'auth/refresh.admin', consoles: ['admin/ai.sidecar-off'] })
    await renderRoute({ history: ['/settings'] })

    const section = await screen.findByRole('region', { name: '系统控制台' })
    expect(await within(section).findByRole('alert')).toHaveTextContent('系统目录暂不可用，请稍后刷新。')
  })
})

/**
 * The system colour scheme as a page sees it through matchMedia: `set` changes it and tells every
 * list the page asked for, as the browser does when the user switches the system theme.
 */
function controlSystemTheme(initial: 'dark' | 'light') {
  let dark = initial === 'dark'
  const lists: EventTarget[] = []
  vi.spyOn(window, 'matchMedia').mockImplementation((query: string): MediaQueryList => {
    const list: MediaQueryList = Object.assign(new EventTarget(), {
      get matches() {
        return query === '(prefers-color-scheme: dark)' ? dark : false
      },
      media: query,
      onchange: null,
      addListener: () => undefined,
      removeListener: () => undefined,
    })
    lists.push(list)
    return list
  })
  return {
    set(scheme: 'dark' | 'light') {
      dark = scheme === 'dark'
      for (const list of lists) list.dispatchEvent(new Event('change'))
    },
  }
}

describe('settings · 外观', () => {
  it('names the theme the system resolves to when following it, and follows a change of the system theme [A-W7-45]', async () => {
    const user = userEvent.setup()
    const system = controlSystemTheme('dark')
    serve({ renewal: 'auth/refresh.ok' })
    await renderRoute({ history: ['/settings'] })
    const themes = within(await screen.findByRole('region', { name: '外观' })).getByRole('group', { name: '主题' })

    await user.click(within(themes).getByRole('radio', { name: /^跟随系统/ }))

    expect(within(themes).getByRole('radio', { name: /^跟随系统/ })).toBeChecked()
    expect(within(themes).getByText('当前为深色')).toBeInTheDocument()
    expect(document.documentElement).toHaveAttribute('data-theme', 'dark')

    act(() => {
      system.set('light')
    })
    expect(await within(themes).findByText('当前为浅色')).toBeInTheDocument()
    expect(document.documentElement).toHaveAttribute('data-theme', 'light')
  })
})

describe('settings · diagnostics', () => {
  it('lists the errors this tab caught, newest first, reads them again on request and copies them for support', async () => {
    const user = userEvent.setup()
    serve({ renewal: 'auth/refresh.ok' })
    reportFrontendError('panel:最新报价', new TypeError('price is undefined'))
    await renderRoute({ history: ['/settings'] })
    await settingsShown()

    const diagnostics = screen.getByRole('region', { name: '诊断' })
    expect(diagnostics).toHaveTextContent('本标签页打开以来记录到 1 个前端错误')
    expect(within(diagnostics).getByRole('list', { name: '最近的前端错误' })).toHaveTextContent(
      'panel:最新报价TypeError: price is undefined',
    )

    reportFrontendError('promise', 'stream closed')
    await user.click(within(diagnostics).getByRole('button', { name: '重新读取' }))
    const items = within(within(diagnostics).getByRole('list', { name: '最近的前端错误' })).getAllByRole('listitem')
    expect(items.map((item) => item.textContent)).toEqual([
      expect.stringContaining('stream closed'),
      expect.stringContaining('price is undefined'),
    ])

    const writeText = vi.fn<(text: string) => Promise<void>>(() => Promise.resolve())
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
    await user.click(within(diagnostics).getByRole('button', { name: '复制诊断信息' }))
    expect(writeText).toHaveBeenCalledWith(expect.stringContaining('"scope": "panel:最新报价"'))
    expect(within(diagnostics).getByRole('status')).toHaveTextContent('已复制，可粘贴给支持人员')
    expect(within(diagnostics).queryByRole('textbox', { name: '诊断信息' })).not.toBeInTheDocument()

    // Without clipboard access the same text is there to select and copy by hand.
    writeText.mockImplementation(() => Promise.reject(new DOMException('denied', 'NotAllowedError')))
    await user.click(within(diagnostics).getByRole('button', { name: '复制诊断信息' }))
    expect(within(diagnostics).getByRole('status')).toHaveTextContent('无法自动复制，请从下面的文本框中手动复制')
    const text = within(diagnostics).getByRole('textbox', { name: '诊断信息' })
    expect(text).toHaveAttribute('readonly')
    expect(text).toHaveValue(writeText.mock.calls[0]?.[0])
  })
})

describe('settings · 外观 for every user', () => {
  it('always offers the theme and says it belongs to this browser, warning about storage only while the browser refuses it [A-T7-03] [A-T7-04]', async () => {
    const user = userEvent.setup()
    serve({ renewal: 'auth/refresh.ok' })
    await renderRoute({ history: ['/settings'] })
    const appearance = await screen.findByRole('region', { name: '外观' })
    const notice = '浏览器无法保存偏好，当前主题仅在本次会话生效。'

    expect(within(appearance).getByRole('group', { name: '主题' })).toBeInTheDocument()
    expect(within(appearance).getByText('只影响这台浏览器；已打开的其他标签页会立即同步。')).toBeInTheDocument()
    expect(within(appearance).queryByText(notice)).not.toBeInTheDocument()

    const refuse = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('quota', 'QuotaExceededError')
    })
    await user.click(within(appearance).getByRole('radio', { name: /^深色/ }))
    expect(within(appearance).getByRole('status')).toHaveTextContent(notice)

    refuse.mockRestore()
    await user.click(within(appearance).getByRole('radio', { name: /^浅色/ }))
    expect(within(appearance).queryByText(notice)).not.toBeInTheDocument()
    expect(document.documentElement).toHaveAttribute('data-theme', 'light')
  })
})
