import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest'

import { sample } from '@test/fixtures/samples'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'
import { renderRoute } from '@test/render-route'

// The shell and the pages these tests land on are lazy chunks; load them once up front so the first
// test does not pay for transforming them inside its own time budget.
beforeAll(async () => {
  await Promise.all([
    import('@/app/shell'),
    import('@/app/shell/AccountMenu'),
    import('@/app/shell/CommandPalette'),
    import('@/pages/dashboard'),
    import('@/pages/settings'),
    import('@/pages/design'),
  ])
}, 30_000)

/** Media queries as on a screen `width` pixels wide (the shared setup answers as a narrow one). */
function screenWidth(width: number): void {
  const original = window.matchMedia
  window.matchMedia = (query: string): MediaQueryList => {
    const list = original(query)
    const minimum = /min-width:\s*(\d+)px/.exec(query)?.[1]
    return minimum === undefined ? list : Object.assign(list, { matches: width >= Number(minimum) })
  }
}
const narrowScreens = window.matchMedia
afterEach(() => {
  window.matchMedia = narrowScreens
})

interface Calls {
  refresh: number
  me: number
  logout: number
  logoutAll: number
}

/**
 * Answers the auth endpoints the workspace may call and counts them. `refresh` and `me` choose the
 * renewal and profile answers; `logout` the sign-out answer.
 */
function serveAuth({
  refresh = 'ok',
  me = 'ok',
  logout = 'ok',
  logoutAll = 'ok',
}: {
  refresh?: 'ok' | 'ok-without-user' | 'rejected'
  me?: 'ok' | 'failed'
  logout?: 'ok' | 'failed'
  logoutAll?: 'ok' | 'unavailable'
} = {}): Calls {
  const calls: Calls = { refresh: 0, me: 0, logout: 0, logoutAll: 0 }
  server.use(
    http.post('/api/auth/refresh', () => {
      calls.refresh += 1
      if (refresh === 'rejected') return respondWith('auth/refresh.rejected')
      if (refresh === 'ok') return respondWith('auth/refresh.ok')
      // The shared renewal sample without its optional user, as the backend may send it.
      const { headers } = sample('auth/refresh.ok')
      return HttpResponse.json(
        {
          code: 200,
          message: 'Success',
          data: { accessToken: 'refreshed-token-for-analyst', tokenType: 'Bearer', expiresIn: 86_400_000 },
        },
        { headers },
      )
    }),
    http.get('/api/auth/me', () => {
      calls.me += 1
      return respondWith(me === 'ok' ? 'auth/me.ok' : 'auth/me.failed')
    }),
    // The shell's pulse strip reads the fused BTC and ETH prices and the unread alert count.
    http.get('/api/market/price', ({ request }) =>
      respondWith(
        new URL(request.url).searchParams.get('symbol') === 'ETH-USDT' ? 'market/price.eth' : 'market/price.btc',
      ),
    ),
    http.get('/api/alerts/unread/count', () => respondWith('alerts/unread-count.ok')),
    http.post('/api/auth/logout', () => {
      calls.logout += 1
      return respondWith(logout === 'ok' ? 'auth/logout.ok' : 'auth/logout.failed')
    }),
    http.post('/api/auth/logout-all', () => {
      calls.logoutAll += 1
      return respondWith(logoutAll === 'ok' ? 'auth/logout-all.ok' : 'auth/logout-all.unavailable')
    }),
  )
  return calls
}

describe('workspace guard', () => {
  it('sends a visitor without a session to sign in, remembering the page, and asks for no profile [A-S7-24]', async () => {
    const calls = serveAuth({ refresh: 'rejected' })
    const { router } = await renderRoute({ history: ['/settings?tab=account'] })

    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/login')
    })
    expect(router.state.location.search).toEqual({ redirect: '/settings?tab=account' })
    expect(calls).toEqual({ refresh: 1, me: 0, logout: 0, logoutAll: 0 })
  })

  it('renews a session from the refresh cookie and shows the user the renewal names, without asking /auth/me', async () => {
    const calls = serveAuth()
    await renderRoute({ history: ['/settings'] })

    expect(await screen.findByRole('heading', { name: '设置', level: 1 })).toBeInTheDocument()
    expect(await screen.findByText('值守分析员', { selector: 'p' })).toBeInTheDocument()
    expect(calls).toEqual({ refresh: 1, me: 0, logout: 0, logoutAll: 0 })
  })

  it('asks /auth/me for the profile when the renewal does not include it', async () => {
    const calls = serveAuth({ refresh: 'ok-without-user' })
    await renderRoute({ history: ['/settings'] })

    const identity = await screen.findByRole('region', { name: '账户' })
    expect(await within(identity).findByText('值守分析员')).toBeInTheDocument()
    expect(within(identity).getByText('analyst')).toBeInTheDocument()
    expect(within(identity).getByText('用户')).toBeInTheDocument()
    expect(calls.me).toBe(1)
  })

  it('says the identity is unconfirmed when the profile cannot be read, never a guessed name, and recovers on retry [A-W7-22→M69]', async () => {
    const user = userEvent.setup()
    serveAuth({ refresh: 'ok-without-user', me: 'failed' })
    await renderRoute({ history: ['/settings'] })

    const identity = await screen.findByRole('region', { name: '账户' })
    expect(await within(identity).findByText('无法确认身份')).toBeInTheDocument()
    expect(screen.getAllByText('身份未确认').length).toBeGreaterThan(0)
    expect(screen.queryByText('Admin')).not.toBeInTheDocument()

    serveAuth({ refresh: 'ok-without-user', me: 'ok' })
    await user.click(within(identity).getByRole('button', { name: '重试' }))
    expect(await within(identity).findByText('值守分析员')).toBeInTheDocument()
  })

  it('opens the default workspace for the bare address', async () => {
    serveAuth()
    const { router } = await renderRoute({ history: ['/'] })

    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/dashboard')
    })
  })
})

describe('workspace shell', () => {
  it('offers the task groups that have pages in the sidebar, marking the current one in words [A-W7-08→M69]', async () => {
    const user = userEvent.setup()
    serveAuth()
    const { router } = await renderRoute({ history: ['/settings'] })
    const sidebar = await screen.findByRole('complementary', { name: '侧栏' })
    const groups = within(sidebar).getByRole('navigation', { name: '主导航' })
    expect(
      within(groups)
        .getAllByRole('heading', { level: 2 })
        .map((heading) => heading.textContent),
    ).toEqual(['观察', '调查', '验证', '数据与运行'])

    await user.click(within(groups).getByRole('link', { name: '运行总览' }))

    await waitFor(() => {
      expect(router.state.location.pathname).toBe('/dashboard')
    })
    expect(within(groups).getByRole('heading', { name: '观察（当前所在）' })).toBeInTheDocument()
    expect(within(groups).getByRole('link', { name: '运行总览' })).toHaveAttribute('aria-current', 'page')
    expect(await screen.findByRole('heading', { name: '运行总览', level: 1 })).toBeInTheDocument()
  })

  it('keeps the top bar to one row of status and tools, and marks settings in the sidebar while it is open [A-W7-09→M69]', async () => {
    serveAuth()
    await renderRoute({ history: ['/settings'] })

    const banner = await screen.findByRole('banner')
    expect(within(banner).queryByRole('navigation')).not.toBeInTheDocument()
    expect(within(banner).queryByRole('link', { name: '设置' })).not.toBeInTheDocument()
    expect(within(banner).getByRole('region', { name: '脉搏条' })).toBeInTheDocument()
    const sidebar = screen.getByRole('complementary', { name: '侧栏' })
    expect(within(sidebar).getByRole('link', { name: '设置' })).toHaveAttribute('aria-current', 'page')
    // The product mark at its head is what folds and unfolds it.
    expect(
      within(sidebar)
        .getByRole('button', { name: /^(收起|展开)侧栏$/ })
        .querySelector('svg'),
    ).not.toBeNull()
  })

  it('folds and unfolds the sidebar with Ctrl+B and keeps the choice for this browser', async () => {
    const user = userEvent.setup()
    serveAuth()
    screenWidth(1100)
    await renderRoute({ history: ['/settings'] })
    const sidebar = await screen.findByRole('complementary', { name: '侧栏' })
    // Narrower than 1280 with no choice kept: the sidebar starts folded.
    expect(within(sidebar).getByRole('button', { name: '展开侧栏' })).toBeInTheDocument()

    await user.keyboard('{Control>}b{/Control}')
    expect(within(sidebar).getByRole('button', { name: '收起侧栏' })).toBeInTheDocument()
    expect(JSON.parse(localStorage.getItem('cg.sidebar') ?? 'null')).toEqual({ folded: false, width: 240 })

    await user.keyboard('{Control>}b{/Control}')
    expect(within(sidebar).getByRole('button', { name: '展开侧栏' })).toBeInTheDocument()
    expect(JSON.parse(localStorage.getItem('cg.sidebar') ?? 'null')).toEqual({ folded: true, width: 240 })
  })

  it('leaves the sidebar alone on Ctrl+B where it is hidden: nothing to see, so no choice is kept', async () => {
    const user = userEvent.setup()
    serveAuth()
    await renderRoute({ history: ['/settings'] })
    await screen.findByRole('heading', { name: '设置', level: 1 })

    await user.keyboard('{Control>}b{/Control}')
    expect(localStorage.getItem('cg.sidebar')).toBeNull()
  })

  it('leaves the sidebar alone on Ctrl+B while a dialog is open', async () => {
    const user = userEvent.setup()
    serveAuth()
    screenWidth(1440)
    await renderRoute({ history: ['/settings'] })
    const sidebar = await screen.findByRole('complementary', { name: '侧栏' })
    await user.keyboard('{Control>}k{/Control}')
    await screen.findByRole('dialog', { name: '命令面板' })

    await user.keyboard('{Control>}b{/Control}')
    expect(within(sidebar).getByRole('button', { name: '收起侧栏', hidden: true })).toBeInTheDocument()
    expect(localStorage.getItem('cg.sidebar')).toBeNull()
  })

  it('offers a link that skips to the main content', async () => {
    serveAuth()
    await renderRoute({ history: ['/settings'] })

    const skip = await screen.findByRole('link', { name: '跳到主要内容' })
    expect(skip).toHaveAttribute('href', '#main-content')
    expect(screen.getByRole('main')).toHaveAttribute('id', 'main-content')
  })

  it('names the product and keeps the signed-in user in the sidebar', async () => {
    serveAuth()
    await renderRoute({ history: ['/settings'] })

    for (const home of await screen.findAllByRole('link', { name: /^CryptoGuard/ })) {
      expect(home).toHaveAttribute('href', '/')
    }
    const card = await screen.findByRole('button', { name: '账户：值守分析员' })
    expect(card).toHaveTextContent('analyst · 用户')
  })

  it('shows who is signed in in the account menu and opens their settings from it [A-W7-09→M69] [A-W7-12→M69]', async () => {
    const user = userEvent.setup()
    serveAuth()
    const { router } = await renderRoute({ history: ['/settings'] })

    await user.click(await screen.findByRole('button', { name: '账户：值守分析员' }))
    const menu = await screen.findByRole('menu')
    expect(within(menu).getByText('analyst · 用户')).toBeInTheDocument()

    await user.click(within(menu).getByRole('menuitem', { name: '账户与设置' }))
    expect(router.state.location.pathname).toBe('/settings')
  })

  it('opens the narrow-screen navigation as a dialog and closes it after a choice [A-W7-30]', async () => {
    const user = userEvent.setup()
    serveAuth()
    await renderRoute({ history: ['/settings'] })

    await user.click(await screen.findByRole('button', { name: '打开导航' }))
    const drawer = await screen.findByRole('dialog', { name: '导航' })
    await user.click(within(drawer).getByRole('link', { name: '设置' }))
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '导航' })).not.toBeInTheDocument()
    })
  })
})

describe('workspace shell · page changes', () => {
  it('closes the narrow-screen navigation whenever the page changes, not only after a choice in it [A-W7-30]', async () => {
    const user = userEvent.setup()
    serveAuth()
    const { router } = await renderRoute({ history: ['/settings'] })

    await user.click(await screen.findByRole('button', { name: '打开导航' }))
    await screen.findByRole('dialog', { name: '导航' })
    router.history.push('/design')

    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '导航' })).not.toBeInTheDocument()
    })
    expect(router.state.location.pathname).toBe('/design')
  })

  it('names the document after the page it shows', async () => {
    serveAuth()
    const { router } = await renderRoute({ history: ['/settings'] })

    await waitFor(() => {
      expect(document.title).toBe('设置 · CryptoGuard')
    })
    router.history.push('/design')
    await waitFor(() => {
      expect(document.title).toBe('设计走查 · CryptoGuard')
    })
  })

  it('ends a session that another tab changed while this page was in the back/forward cache [A-S7-07→M33]', async () => {
    serveAuth()
    const { platform } = await renderRoute({ history: ['/settings'] })
    await screen.findByRole('button', { name: '账户：值守分析员' })
    const ended = vi.fn<(reason: string) => void>()
    platform.session.onInvalidated(ended)

    localStorage.setItem('cg.session-change', `signed-out:${'0'.repeat(32)}`)
    window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }))

    expect(ended).toHaveBeenCalledTimes(1)
    expect(ended).toHaveBeenCalledWith('signed-out')
    expect(platform.session.token()).toBeUndefined()
  })
})

describe('command palette', () => {
  it('opens with Ctrl+K, finds a page by name and goes there with Enter', async () => {
    const user = userEvent.setup()
    serveAuth()
    const { router } = await renderRoute({ history: ['/settings?from=palette'] })
    await screen.findByRole('heading', { name: '设置', level: 1 })

    await user.keyboard('{Control>}k{/Control}')
    const palette = await screen.findByRole('dialog', { name: '命令面板' })
    const search = within(palette).getByRole('combobox')
    await waitFor(() => {
      expect(search).toHaveFocus()
    })
    await user.type(search, '设置')
    await user.keyboard('{Enter}')

    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '命令面板' })).not.toBeInTheDocument()
    })
    expect(router.state.location.search).toEqual({})
  })

  it('matches the English name and pinyin as well as the Chinese name', async () => {
    const user = userEvent.setup()
    serveAuth()
    await renderRoute({ history: ['/settings'] })
    await screen.findByRole('heading', { name: '设置', level: 1 })

    await user.click(screen.getByRole('button', { name: '搜索页面与操作' }))
    const palette = await screen.findByRole('dialog', { name: '命令面板' })
    await user.type(within(palette).getByRole('combobox'), 'shezhi')
    expect(within(palette).getByRole('option', { name: /设置/ })).toBeInTheDocument()
    expect(within(palette).queryByRole('option', { name: /退出登录/ })).not.toBeInTheDocument()
  })

  it('says so when nothing matches', async () => {
    const user = userEvent.setup()
    serveAuth()
    await renderRoute({ history: ['/settings'] })
    await screen.findByRole('heading', { name: '设置', level: 1 })

    await user.keyboard('{Control>}k{/Control}')
    const palette = await screen.findByRole('dialog', { name: '命令面板' })
    // No page name, keyword or path holds six z's.
    await user.type(within(palette).getByRole('combobox'), 'zzzzzz')
    expect(await within(palette).findByText('没有匹配的页面或操作')).toBeInTheDocument()
    expect(within(palette).queryByRole('option')).not.toBeInTheDocument()
  })

  it('closes with Escape and gives focus back to what opened it', async () => {
    const user = userEvent.setup()
    serveAuth()
    await renderRoute({ history: ['/settings'] })
    await screen.findByRole('heading', { name: '设置', level: 1 })

    const opener = screen.getByRole('button', { name: '搜索页面与操作' })
    await user.click(opener)
    await screen.findByRole('dialog', { name: '命令面板' })
    await user.keyboard('{Escape}')

    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '命令面板' })).not.toBeInTheDocument()
    })
    expect(opener).toHaveFocus()
  })

  it('starts signing out from the palette with the same confirmation', async () => {
    const user = userEvent.setup()
    serveAuth()
    await renderRoute({ history: ['/settings'] })
    await screen.findByRole('heading', { name: '设置', level: 1 })

    await user.keyboard('{Control>}k{/Control}')
    const palette = await screen.findByRole('dialog', { name: '命令面板' })
    await user.type(within(palette).getByRole('combobox'), '退出')
    await user.keyboard('{Enter}')

    expect(await screen.findByRole('alertdialog', { name: '退出登录' })).toBeInTheDocument()
  })
})

describe('signing out', () => {
  it('asks first, and cancelling sends nothing [A-W7-10] [A-W7-36→M69]', async () => {
    const user = userEvent.setup()
    const calls = serveAuth()
    const { platform } = await renderRoute({ history: ['/settings'] })
    const ended = vi.fn<(reason: string) => void>()
    platform.session.onInvalidated(ended)

    await user.click(await screen.findByRole('button', { name: '退出登录' }))
    const dialog = await screen.findByRole('alertdialog', { name: '退出登录' })
    expect(within(dialog).getByText('确定要退出登录吗？这台浏览器上其他标签页也会一并退出。')).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: '取消' }))

    await waitFor(() => {
      expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument()
    })
    expect(calls.logout).toBe(0)
    expect(ended).not.toHaveBeenCalled()
    expect(platform.session.token()).toBeDefined()
  })

  it('signs out at the backend once and ends the session here as signed-out [A-W7-11→M69]', async () => {
    const user = userEvent.setup()
    const calls = serveAuth()
    const { platform } = await renderRoute({ history: ['/settings'] })
    const ended = vi.fn<(reason: string) => void>()
    platform.session.onInvalidated(ended)

    await user.click(await screen.findByRole('button', { name: '退出登录' }))
    const dialog = await screen.findByRole('alertdialog', { name: '退出登录' })
    await user.click(within(dialog).getByRole('button', { name: '退出登录' }))

    await waitFor(() => {
      expect(ended).toHaveBeenCalledWith('signed-out')
    })
    expect(calls.logout).toBe(1)
    expect(platform.session.token()).toBeUndefined()
  })

  it('ends the session here even when the backend fails to sign out', async () => {
    const user = userEvent.setup()
    serveAuth({ logout: 'failed' })
    const { platform } = await renderRoute({ history: ['/settings'] })
    const ended = vi.fn<(reason: string) => void>()
    platform.session.onInvalidated(ended)

    await user.click(await screen.findByRole('button', { name: '退出登录' }))
    const dialog = await screen.findByRole('alertdialog', { name: '退出登录' })
    await user.click(within(dialog).getByRole('button', { name: '退出登录' }))

    await waitFor(() => {
      expect(ended).toHaveBeenCalledWith('signed-out')
    })
    expect(platform.session.token()).toBeUndefined()
  })

  it('signs out on every device once confirmed, and ends the session here [FR-26→M97]', async () => {
    const user = userEvent.setup()
    const calls = serveAuth()
    const { platform } = await renderRoute({ history: ['/settings'] })
    const ended = vi.fn<(reason: string) => void>()
    platform.session.onInvalidated(ended)

    await user.click(await screen.findByRole('button', { name: '退出所有设备' }))
    const dialog = await screen.findByRole('alertdialog', { name: '退出所有设备' })
    expect(
      within(dialog).getByText('你在所有设备上的登录都会失效，包括这台浏览器，各处都需要重新登录。'),
    ).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: '退出所有设备' }))

    await waitFor(() => {
      expect(ended).toHaveBeenCalledWith('signed-out')
    })
    expect(calls).toMatchObject({ logoutAll: 1, logout: 0 })
    expect(platform.session.token()).toBeUndefined()
  })

  it('stays signed in and says the other devices are still signed in when the backend could not end them [FR-26→M97]', async () => {
    const user = userEvent.setup()
    const calls = serveAuth({ logoutAll: 'unavailable' })
    const { platform } = await renderRoute({ history: ['/settings'] })
    const ended = vi.fn<(reason: string) => void>()
    platform.session.onInvalidated(ended)

    await user.click(await screen.findByRole('button', { name: '退出所有设备' }))
    const dialog = await screen.findByRole('alertdialog', { name: '退出所有设备' })
    await user.click(within(dialog).getByRole('button', { name: '退出所有设备' }))

    expect(await screen.findByText('其他设备的登录没有结束')).toBeInTheDocument()
    expect(screen.getByText(/这台浏览器仍处于登录状态/)).toBeInTheDocument()
    expect(calls.logoutAll).toBe(1)
    expect(ended).not.toHaveBeenCalled()
    expect(platform.session.token()).toBeDefined()
  })

  it('is offered in the account menu too', async () => {
    const user = userEvent.setup()
    serveAuth()
    await renderRoute({ history: ['/settings'] })

    await user.click(await screen.findByRole('button', { name: '账户：值守分析员' }))
    await user.click(await screen.findByRole('menuitem', { name: '退出登录…' }))
    expect(await screen.findByRole('alertdialog', { name: '退出登录' })).toBeInTheDocument()
  })
})

describe('appearance settings', () => {
  it('opens in the light theme, applies another theme at once and keeps it for this browser [A-W7-33] [A-W7-46] [A-T7-23→M69]', async () => {
    const user = userEvent.setup()
    serveAuth()
    await renderRoute({ history: ['/settings'] })

    const appearance = await screen.findByRole('region', { name: '外观' })
    const themes = within(appearance).getByRole('group', { name: '主题' })
    expect(within(themes).getByRole('radio', { name: /^浅色/ })).toBeChecked()
    expect(document.documentElement).toHaveAttribute('data-theme', 'light')

    await user.click(within(themes).getByRole('radio', { name: /^深色/ }))

    expect(document.documentElement).toHaveAttribute('data-theme', 'dark')
    expect(within(themes).getByRole('radio', { name: /^深色/ })).toBeChecked()
    expect(JSON.parse(localStorage.getItem('cg.appearance') ?? 'null')).toEqual({
      theme: 'dark',
      direction: 'green-up',
      density: 'comfortable',
    })
  })

  it('takes the appearance another tab chose while the workspace is open', async () => {
    serveAuth()
    await renderRoute({ history: ['/settings'] })
    const themes = within(await screen.findByRole('region', { name: '外观' })).getByRole('group', { name: '主题' })

    localStorage.setItem(
      'cg.appearance',
      JSON.stringify({ theme: 'light', direction: 'red-up', density: 'comfortable' }),
    )
    window.dispatchEvent(new StorageEvent('storage', { key: 'cg.appearance', storageArea: localStorage }))

    expect(document.documentElement).toHaveAttribute('data-theme', 'light')
    expect(await within(themes).findByRole('radio', { name: /^浅色/ })).toBeChecked()
  })

  it('switches the colour convention for rising and falling prices', async () => {
    const user = userEvent.setup()
    serveAuth()
    await renderRoute({ history: ['/settings'] })

    const appearance = await screen.findByRole('region', { name: '外观' })
    const directions = within(appearance).getByRole('group', { name: '涨跌颜色' })
    await user.click(within(directions).getByRole('radio', { name: /红涨绿跌/ }))

    expect(document.documentElement).toHaveAttribute('data-direction', 'red-up')
    expect(within(directions).getByText('▲ +1.24%')).toHaveClass('text-up-fg')
  })

  it('says so when the browser cannot keep the choice [A-W7-48]', async () => {
    const user = userEvent.setup()
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('quota', 'QuotaExceededError')
    })
    serveAuth()
    await renderRoute({ history: ['/settings'] })

    const appearance = await screen.findByRole('region', { name: '外观' })
    await user.click(within(appearance).getByRole('radio', { name: /^深色/ }))

    expect(within(appearance).getByRole('status')).toHaveTextContent('浏览器无法保存偏好，当前主题仅在本次会话生效。')
    expect(document.documentElement).toHaveAttribute('data-theme', 'dark')
  })

  it('switches the theme from the command palette [A-T7-23→M69]', async () => {
    const user = userEvent.setup()
    serveAuth()
    await renderRoute({ history: ['/settings'] })
    await screen.findByRole('heading', { name: '设置', level: 1 })

    await user.keyboard('{Control>}k{/Control}')
    const palette = await screen.findByRole('dialog', { name: '命令面板' })
    await user.type(within(palette).getByRole('combobox'), 'qianse')
    await user.keyboard('{Enter}')

    expect(document.documentElement).toHaveAttribute('data-theme', 'light')
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '命令面板' })).not.toBeInTheDocument()
    })
  })
})

describe('design walkthrough', () => {
  it('is reached from the command palette, not the top bar or the sidebar, and says its figures are examples', async () => {
    const user = userEvent.setup()
    serveAuth()
    const { router } = await renderRoute({ history: ['/settings'] })
    await screen.findByRole('heading', { name: '设置', level: 1 })
    expect(within(screen.getByRole('banner')).queryByRole('link', { name: '设计走查' })).not.toBeInTheDocument()
    expect(
      within(screen.getByRole('complementary', { name: '侧栏' })).queryByRole('link', { name: '设计走查' }),
    ).not.toBeInTheDocument()

    await user.keyboard('{Control>}k{/Control}')
    const palette = await screen.findByRole('dialog', { name: '命令面板' })
    await user.type(within(palette).getByRole('combobox'), 'sheji')
    await user.keyboard('{Enter}')

    expect(await screen.findByRole('heading', { name: '设计走查', level: 1 })).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/design')
    expect(screen.getByText('示例数据')).toBeInTheDocument()
    expect(screen.getByRole('table', { name: '各数据源报价与融合状态' })).toBeInTheDocument()
  })
})

describe('workspace shell · the top bar', () => {
  it('holds the account but no theme switch and no decorative clock [A-W7-13] [A-W7-09→M69]', async () => {
    serveAuth()
    await renderRoute({ history: ['/settings'] })
    const banner = await screen.findByRole('banner')

    expect(await within(banner).findByRole('button', { name: '账户：值守分析员' })).toBeInTheDocument()
    expect(
      within(screen.getByRole('complementary', { name: '侧栏' })).queryByRole('button', { name: /^账户/ }),
    ).toBeNull()
    expect(within(banner).queryByRole('radio')).not.toBeInTheDocument()
    expect(within(banner).queryByRole('group', { name: '主题' })).not.toBeInTheDocument()
    expect(within(banner).queryByRole('button', { name: /主题|深色|浅色|亮色|暗色/ })).not.toBeInTheDocument()
    expect(banner.querySelector('time')).toBeNull()
    expect(banner.textContent).not.toMatch(/\d{1,2}:\d{2}/)
  })
})
