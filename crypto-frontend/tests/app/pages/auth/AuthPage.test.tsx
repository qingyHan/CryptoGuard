import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { beforeAll, describe, expect, it, vi } from 'vitest'

import type { PlatformOptions } from '@/app/platform'
import { createSession, type Session } from '@/shared/lib/session'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'
import { renderRoute } from '@test/render-route'

// The scene, the dialog and the forms are lazy chunks; load them once up front, and open the sign-in
// form once, so the first test does not pay for transforming them and for the first dialog render
// inside its own time budget.
beforeAll(async () => {
  await Promise.all([
    import('@/pages/auth/MarketScene'),
    import('@/pages/auth/LoginForm'),
    import('@/pages/auth/RegisterForm'),
    import('@/pages/auth/AboutPanel'),
    import('@/shared/ui/dialog/dialog-impl'),
  ])
  const { unmount } = await renderRoute({ history: ['/login?redirect=%2Fsettings'] })
  await screen.findByRole('textbox', { name: '用户名' }, { timeout: 10_000 })
  unmount()
}, 30_000)

const ANALYST = {
  userId: 7,
  tenantId: 1,
  username: 'analyst',
  displayName: '值守分析员',
  roles: ['ROLE_USER'],
}

function deferred(): { promise: Promise<void>; resolve: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, resolve: () => open?.() }
}

/** Answers the login request with `respond`, counting calls and recording the posted bodies. */
function serveLogin(respond: () => Response | Promise<Response>): { bodies: unknown[] } {
  const bodies: unknown[] = []
  server.use(
    http.post('/api/auth/login', async ({ request }) => {
      const body: unknown = await request.json()
      bodies.push(body)
      return respond()
    }),
  )
  return { bodies }
}

/** The sign-in dialog, which opens by itself when the page is given a redirect or a reason. */
function signIn(): HTMLElement {
  return screen.getByRole('dialog', { name: '登录' })
}

function usernameField(): HTMLElement {
  return within(signIn()).getByRole('textbox', { name: '用户名' })
}

function passwordField(): HTMLElement {
  return within(signIn()).getByLabelText('密码')
}

function submitButton(): HTMLElement {
  return within(signIn()).getByRole('button', { name: '登录' })
}

/** The dialog and its form load on demand; resolves once the form is on screen. */
async function formShown(): Promise<void> {
  await screen.findByRole('textbox', { name: '用户名' })
}

async function fillAndSubmit(username = 'analyst', password = 's3cret'): Promise<void> {
  const user = userEvent.setup()
  await user.type(usernameField(), username)
  await user.type(passwordField(), password)
  await user.click(submitButton())
}

/** Answers what the workspace shell reads once a page inside it opens: the profile and the unread count. */
function serveWorkspaceShell(): void {
  server.use(
    http.get('/api/auth/me', () => respondWith('auth/me.ok')),
    http.get('/api/alerts/unread/count', () => respondWith('alerts/unread-count.ok')),
  )
}

/** Lets late network responses and the work they trigger run to completion. */
function settle(ms = 50): Promise<void> {
  return new Promise<void>((resolve) => setTimeout(resolve, ms))
}

describe('AuthPage · sign-in · form (behaviour 14)', () => {
  it('shows the sign-in heading and the two fields with the autocomplete hints password managers need', async () => {
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    expect(screen.getByRole('heading', { name: '登录' })).toBeInTheDocument()
    expect(usernameField()).toHaveAttribute('autocomplete', 'username')
    expect(passwordField()).toHaveAttribute('autocomplete', 'current-password')
    expect(passwordField()).toHaveAttribute('type', 'password')
    expect(submitButton()).toBeEnabled()
  })

  // WAI-ARIA toggle button: one fixed name, the state carried by aria-pressed alone.
  it('reveals and hides the password with a toggle whose name stays the same and whose state is pressed', async () => {
    const user = userEvent.setup()
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()
    await user.type(passwordField(), 's3cret')

    const toggle = screen.getByRole('button', { name: '显示密码' })
    expect(toggle).toHaveAttribute('aria-pressed', 'false')

    await user.click(toggle)
    expect(passwordField()).toHaveAttribute('type', 'text')
    expect(passwordField()).toHaveValue('s3cret')
    expect(screen.getByRole('button', { name: '显示密码' })).toHaveAttribute('aria-pressed', 'true')
    expect(screen.getByRole('button', { name: '显示密码' })).toBe(toggle)
    expect(screen.queryByRole('button', { name: '隐藏密码' })).not.toBeInTheDocument()

    await user.click(toggle)
    expect(passwordField()).toHaveAttribute('type', 'password')
    expect(screen.getByRole('button', { name: '显示密码' })).toHaveAttribute('aria-pressed', 'false')
  })

  it('validates a field when it loses focus', async () => {
    const user = userEvent.setup()
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await user.click(usernameField())
    await user.tab()

    expect(screen.getByText('请输入用户名')).toBeInTheDocument()
    expect(screen.queryByText('请输入密码')).not.toBeInTheDocument()
  })

  it('treats whitespace as empty', async () => {
    const user = userEvent.setup()
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await user.type(usernameField(), '   ')
    await user.type(passwordField(), '  ')
    await user.tab()

    expect(screen.getByText('请输入用户名')).toBeInTheDocument()
    expect(screen.getByText('请输入密码')).toBeInTheDocument()
  })

  it('says the service could not be reached when a page could not renew the sign-in, and nothing when it was refused', async () => {
    server.use(
      http.post('/api/auth/refresh', () => HttpResponse.json({ code: 503, message: 'unavailable' }, { status: 503 })),
    )
    const first = await renderRoute({ history: ['/alerts'] })
    await waitFor(() => {
      expect(first.router.state.location.pathname).toBe('/login')
    })
    expect(first.router.state.location.search).toMatchObject({ redirect: '/alerts', reason: 'unavailable' })
    expect(await screen.findByText(/暂时连不上服务，无法确认登录状态/)).toBeInTheDocument()
    first.unmount()

    server.use(http.post('/api/auth/refresh', () => respondWith('auth/refresh.rejected')))
    const second = await renderRoute({ history: ['/alerts'] })
    await waitFor(() => {
      expect(second.router.state.location.pathname).toBe('/login')
    })
    expect(second.router.state.location.search).not.toHaveProperty('reason')
    expect(screen.queryByText(/暂时连不上服务/)).not.toBeInTheDocument()
  })

  it('validates both fields on submit and sends nothing while they are empty', async () => {
    const user = userEvent.setup()
    const { bodies } = serveLogin(() => respondWith('auth/login.ok'))
    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await user.click(submitButton())
    await settle()

    expect(screen.getByText('请输入用户名')).toBeInTheDocument()
    expect(screen.getByText('请输入密码')).toBeInTheDocument()
    expect(bodies).toEqual([])
    expect(router.state.location.pathname).toBe('/login')
  })

  it('sends nothing when only the username is whitespace', async () => {
    const user = userEvent.setup()
    const { bodies } = serveLogin(() => respondWith('auth/login.ok'))
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await user.type(usernameField(), '  ')
    await user.type(passwordField(), 's3cret')
    await user.click(submitButton())
    await settle()

    expect(screen.getByText('请输入用户名')).toBeInTheDocument()
    expect(screen.queryByText('请输入密码')).not.toBeInTheDocument()
    expect(bodies).toEqual([])
  })

  it('clears a field error as soon as that field is edited, leaving the other one', async () => {
    const user = userEvent.setup()
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()
    await user.click(submitButton())
    expect(screen.getByText('请输入用户名')).toBeInTheDocument()
    expect(screen.getByText('请输入密码')).toBeInTheDocument()

    await user.type(usernameField(), 'a')

    expect(screen.queryByText('请输入用户名')).not.toBeInTheDocument()
    expect(screen.getByText('请输入密码')).toBeInTheDocument()
  })
})

describe('AuthPage · sign-in · submitting (behaviour 15)', () => {
  it('disables the button and says it is signing in, and a second activation sends nothing more [A-S7-32]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const { bodies } = serveLogin(async () => {
      await gate.promise
      return respondWith('auth/login.ok')
    })
    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await fillAndSubmit()
    const pending = await screen.findByRole('button', { name: '正在登录…' })
    expect(pending).toBeDisabled()

    await user.click(pending)
    await user.type(passwordField(), '{Enter}')
    await settle()
    expect(bodies).toHaveLength(1)

    gate.resolve()
    await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
    expect(bodies).toEqual([{ username: 'analyst', password: 's3cret' }])
  })
})

describe('AuthPage · sign-in · failures (behaviour 16)', () => {
  it('reports wrong credentials inside the form, once, and stays signed out', async () => {
    serveLogin(() => respondWith('auth/login.rejected'))
    const { router, platform } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await fillAndSubmit('analyst', 'wrong')

    expect(await screen.findByRole('alert')).toHaveTextContent('用户名或密码不正确')
    expect(screen.getAllByRole('alert')).toHaveLength(1)
    expect(screen.queryByText('认证失败，请重新登录')).not.toBeInTheDocument()
    expect(platform.session.token()).toBeUndefined()
    expect(router.state.location.pathname).toBe('/login')
    expect(submitButton()).toBeEnabled()
  })

  it('asks the user to check the network when the server cannot be reached', async () => {
    serveLogin(() => HttpResponse.error())
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await fillAndSubmit()

    expect(await screen.findByRole('alert')).toHaveTextContent('无法连接服务器，请检查网络后重试')
  })

  it('asks the user to wait after too many attempts', async () => {
    serveLogin(() => HttpResponse.json({ code: 429, message: 'Too Many Requests' }, { status: 429 }))
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await fillAndSubmit()

    expect(await screen.findByRole('alert')).toHaveTextContent('尝试次数过多，请稍后再试')
  })

  it.each([503, 20_003])('reports an unavailable service together with its trace id for code %s', async (code) => {
    serveLogin(() =>
      HttpResponse.json(
        { code, message: 'Authentication backend unavailable' },
        { status: 503, headers: { 'X-Trace-Id': 'trace-login-503' } },
      ),
    )
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await fillAndSubmit()

    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent('服务暂时不可用，请稍后再试')
    expect(alert).toHaveTextContent('trace-login-503')
  })

  it('reports a malformed response together with its trace id and does not sign in [A-S7-05]', async () => {
    serveLogin(() =>
      HttpResponse.json(
        { code: 200, message: '登录成功', data: { accessToken: '', user: ANALYST } },
        { headers: { 'X-Trace-Id': 'trace-login-bad' } },
      ),
    )
    const { router, platform } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await fillAndSubmit()

    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent('服务返回的数据格式异常，请联系管理员')
    expect(alert).toHaveTextContent('trace-login-bad')
    expect(platform.session.token()).toBeUndefined()
    expect(router.state.location.pathname).toBe('/login')
  })

  it("shows the server's own message for any other business failure", async () => {
    serveLogin(() =>
      HttpResponse.json({ code: 4003, message: '账号已被停用，请联系管理员', traceId: 'trace-disabled' }),
    )
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await fillAndSubmit()

    expect(await screen.findByRole('alert')).toHaveTextContent('账号已被停用，请联系管理员')
  })
})

describe('AuthPage · sign-in · success (behaviour 17)', () => {
  it('stores the token in the session and replaces the login entry with the requested page', async () => {
    serveLogin(() => respondWith('auth/login.ok'))
    const { router, platform } = await renderRoute({ history: ['/previous', '/login?redirect=%2Falerts'] })
    await formShown()

    await fillAndSubmit()

    await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
    expect(platform.session.token()).toBe('access-token-for-analyst')

    router.history.back()
    await waitFor(() => expect(router.state.location.pathname).toBe('/previous'))
  })

  it('keeps the query of the requested page', async () => {
    serveLogin(() => respondWith('auth/login.ok'))
    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts%3Fstatus%3Dopen'] })
    await formShown()

    await fillAndSubmit()

    await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
    expect(router.state.location.searchStr).toBe('?status=open')
  })

  it.each([
    ['an address on another site', '/login?redirect=%2F%2Fevil.example.com'],
    ['the login page itself', '/login?redirect=%2Flogin'],
  ])('goes to /dashboard when the redirect is %s', async (_label, entry) => {
    serveLogin(() => respondWith('auth/login.ok'))
    const { router } = await renderRoute({ history: [entry] })
    await formShown()

    await fillAndSubmit()

    await waitFor(() => expect(router.state.location.pathname).toBe('/dashboard'))
  })

  it('goes to /dashboard when there is no redirect at all, signing in from the top bar', async () => {
    serveLogin(() => respondWith('auth/login.ok'))
    serveWorkspaceShell()
    const { router } = await renderRoute({ history: ['/login'] })
    await userEvent.setup().click(screen.getByRole('button', { name: '登录' }))
    await formShown()

    await fillAndSubmit()

    await waitFor(() => expect(router.state.location.pathname).toBe('/dashboard'))
  })
})

describe('AuthPage · sign-in · late results (behaviour 18)', () => {
  it('does not navigate when the page was left before the sign-in finished [A-S7-30]', async () => {
    const gate = deferred()
    let answered = false
    serveLogin(async () => {
      await gate.promise
      answered = true
      return respondWith('auth/login.ok')
    })
    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()
    await fillAndSubmit()
    await screen.findByRole('button', { name: '正在登录…' })

    router.history.push('/elsewhere')
    await waitFor(() => expect(router.state.location.pathname).toBe('/elsewhere'))
    gate.resolve()
    await vi.waitFor(() => expect(answered).toBe(true))
    await settle()

    expect(router.state.location.pathname).toBe('/elsewhere')
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('neither navigates nor shows a failure after the page is unmounted [A-S7-30]', async () => {
    const gate = deferred()
    let answered = false
    serveLogin(async () => {
      await gate.promise
      answered = true
      return respondWith('auth/login.rejected')
    })
    const { router, unmount } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()
    await fillAndSubmit()
    await screen.findByRole('button', { name: '正在登录…' })

    unmount()
    gate.resolve()
    await vi.waitFor(() => expect(answered).toBe(true))
    await settle()

    expect(router.state.location.pathname).toBe('/login')
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
    expect(document.body.textContent).toBe('')
  })
})

describe('AuthPage · sign-in · reason for signing in (behaviour 19)', () => {
  it.each([
    ['session-changed', '其他标签页的登录状态已变更，本页已清空旧会话，请重新登录。'],
    ['signed-out', '你已退出登录。'],
    ['expired', '登录已过期，请重新登录。'],
  ])('explains reason %s and still returns to the requested page afterwards', async (reason, message) => {
    serveLogin(() => respondWith('auth/login.ok'))
    const { router } = await renderRoute({ history: [`/login?reason=${reason}&redirect=%2Falerts`] })
    await formShown()

    expect(screen.getByRole('status')).toHaveTextContent(message)

    await fillAndSubmit()

    await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
  })

  it('shows no reason when none or an unknown one is given', async () => {
    await renderRoute({ history: ['/login?reason=hacked&redirect=%2Falerts'] })
    await formShown()

    expect(screen.getByRole('heading', { name: '登录' })).toBeInTheDocument()
    expect(screen.queryByText(/其他标签页的登录状态已变更/)).not.toBeInTheDocument()
    expect(screen.queryByText('你已退出登录。')).not.toBeInTheDocument()
    expect(screen.queryByText('登录已过期，请重新登录。')).not.toBeInTheDocument()
    expect(screen.queryByText('hacked')).not.toBeInTheDocument()
  })
})

describe('AuthPage · sign-in · already signed in (behaviour 19)', () => {
  it('sends a tab that already holds a token on to /dashboard [A-S7-25]', async () => {
    serveWorkspaceShell()
    const { router, platform } = await renderRoute({ history: ['/elsewhere'] })
    platform.session.signIn('access-token-for-analyst', 7, platform.session.revision())

    router.history.push('/login?redirect=%2Falerts')

    await waitFor(() => expect(router.state.location.pathname).toBe('/dashboard'))
  })

  it('does not try to renew the session just to show the login page [A-S7-24]', async () => {
    let renewals = 0
    server.use(
      http.post('/api/auth/refresh', () => {
        renewals += 1
        return respondWith('auth/refresh.ok')
      }),
    )

    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()
    await settle()

    expect(renewals).toBe(0)
    expect(router.state.location.pathname).toBe('/login')
    expect(screen.getByRole('heading', { name: '登录' })).toBeInTheDocument()
  })
})

type ChannelLike = NonNullable<PlatformOptions['channel']>
type ChannelListener = Parameters<ChannelLike['addEventListener']>[1]

/** Two ends of an in-memory BroadcastChannel: `tab` for the rendered page, `other` for another tab. */
function channelPair(): { tab: ChannelLike; other: ChannelLike } {
  const listeners = { tab: new Set<ChannelListener>(), other: new Set<ChannelListener>() }
  const end = (self: 'tab' | 'other', peer: 'tab' | 'other'): ChannelLike => ({
    postMessage(message: unknown) {
      const data: unknown = structuredClone(message)
      setTimeout(() => {
        for (const listener of listeners[peer]) listener({ data })
      }, 0)
    },
    addEventListener(_type: 'message', listener: ChannelListener) {
      listeners[self].add(listener)
    },
    removeEventListener(_type: 'message', listener: ChannelListener) {
      listeners[self].delete(listener)
    },
    close() {
      listeners[self].clear()
    },
  })
  return { tab: end('tab', 'other'), other: end('other', 'tab') }
}

describe('AuthPage · sign-in · submitting trims the username (behaviour 14)', () => {
  it('sends the username without surrounding spaces and the password as typed', async () => {
    const { bodies } = serveLogin(() => respondWith('auth/login.ok'))
    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await fillAndSubmit('  analyst  ', ' s3cret ')

    await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
    expect(bodies).toEqual([{ username: 'analyst', password: ' s3cret ' }])
  })
})

describe('AuthPage · sign-in · another tab changes the session mid-login (behaviour 16)', () => {
  it.each([
    ['signs in', (other: Session) => other.signIn('other-token', 9, other.revision())],
    ['signs out', (other: Session) => other.signOut()],
  ])('reports that another tab %s and does not sign in [A-S7-12→M69]', async (_label, change) => {
    const gate = deferred()
    let received = false
    serveLogin(async () => {
      received = true
      await gate.promise
      return respondWith('auth/login.ok')
    })
    const { tab, other } = channelPair()
    const otherTab = createSession({ refresh: async () => null, channel: other, locks: null })
    const { router, platform } = await renderRoute({
      history: ['/login?redirect=%2Falerts'],
      platform: { channel: tab, locks: null },
    })
    await formShown()

    await fillAndSubmit()
    await vi.waitFor(() => expect(received).toBe(true))
    change(otherTab)
    await settle(10)
    gate.resolve()

    expect(await screen.findByRole('alert')).toHaveTextContent('其他标签页刚刚变更了登录状态，请重新提交')
    expect(platform.session.token()).toBeUndefined()
    expect(router.state.location.pathname).toBe('/login')
    otherTab.dispose()
  })
})

describe('AuthPage · sign-in · failure without a message (behaviour 16)', () => {
  it('falls back to a generic message when the server gives none', async () => {
    serveLogin(() => HttpResponse.json({ code: 4003, message: '' }))
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })
    await formShown()

    await fillAndSubmit()

    expect(await screen.findByRole('alert')).toHaveTextContent('登录失败，请稍后再试')
  })
})

/** Answers the registration request with `respond`, recording the posted bodies. */
function serveRegister(respond: () => Response | Promise<Response>): { bodies: unknown[] } {
  const bodies: unknown[] = []
  server.use(
    http.post('/api/auth/register', async ({ request }) => {
      bodies.push(await request.json())
      return respond()
    }),
  )
  return { bodies }
}

function signUp(): HTMLElement {
  return screen.getByRole('dialog', { name: '创建账号' })
}

async function signUpShown(): Promise<void> {
  await within(await screen.findByRole('dialog', { name: '创建账号' })).findByRole('textbox', { name: '用户名' })
}

interface SignUpValues {
  username: string
  email: string
  password: string
  confirm: string
}

const EMPTY: SignUpValues = { username: '', email: '', password: '', confirm: '' }

async function fillSignUp(values: Partial<SignUpValues>): Promise<void> {
  const user = userEvent.setup()
  const form = within(signUp())
  const all = { ...EMPTY, ...values }
  const fields: [HTMLElement, string][] = [
    [form.getByRole('textbox', { name: '用户名' }), all.username],
    [form.getByRole('textbox', { name: '邮箱（可选）' }), all.email],
    [form.getByLabelText('密码'), all.password],
    [form.getByLabelText('确认密码'), all.confirm],
  ]
  // One field after another, as a person types.
  await fields
    .filter(([, value]) => value !== '')
    .reduce(async (previous, [field, text]) => {
      await previous
      await user.type(field, text)
    }, Promise.resolve())
  await user.click(form.getByRole('button', { name: '创建账号' }))
}

describe('AuthPage · a visitor', () => {
  it('sees the live market first, with sign-in and sign-up offered in the top bar and no form open', async () => {
    await renderRoute({ history: ['/login'] })

    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('CryptoGuard')
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '登录' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '免费注册' })).toBeInTheDocument()
    const market = await screen.findByRole('region', { name: '实时行情' })
    expect(
      await within(within(market).getByRole('region', { name: '融合价' })).findByText('67,412.50'),
    ).toBeInTheDocument()
    expect(screen.queryByText(/示意/)).not.toBeInTheDocument()
    await waitFor(() => {
      expect(document.title).toBe('登录 · CryptoGuard')
    })
  })

  it('opens what CryptoGuard is with a click, and closes it with a second click or with Escape', async () => {
    const user = userEvent.setup()
    await renderRoute({ history: ['/login'] })
    const about = screen.getByRole('button', { name: '了解 CryptoGuard' })
    expect(about).toHaveAttribute('aria-expanded', 'false')

    await user.click(about)
    expect(about).toHaveAttribute('aria-expanded', 'true')
    expect(await screen.findByText('多源融合')).toBeVisible()

    await user.keyboard('{Escape}')
    expect(about).toHaveAttribute('aria-expanded', 'false')
    expect(about).toHaveFocus()
    expect(screen.getByText('多源融合')).not.toBeVisible()

    await user.unhover(about)
    await user.keyboard('{Enter}')
    expect(screen.getByText('多源融合')).toBeVisible()
    await user.keyboard('{Enter}')
    expect(about).toHaveAttribute('aria-expanded', 'false')
    expect(screen.getByText('多源融合')).not.toBeVisible()
  })

  it('opens what CryptoGuard is under a hovering mouse, and Escape hides it until the pointer leaves', async () => {
    const user = userEvent.setup()
    await renderRoute({ history: ['/login'] })
    const about = screen.getByRole('button', { name: '了解 CryptoGuard' })

    await user.hover(about)
    expect(about).toHaveAttribute('aria-expanded', 'true')
    expect(await screen.findByText('多源融合')).toBeVisible()

    await user.keyboard('{Escape}')
    expect(about).toHaveAttribute('aria-expanded', 'false')
    expect(screen.getByText('多源融合')).not.toBeVisible()

    await user.unhover(about)
    await user.hover(about)
    expect(screen.getByText('多源融合')).toBeVisible()
    await user.unhover(about)
    expect(screen.getByText('多源融合')).not.toBeVisible()
  })

  it('opens the sign-up form from the top bar and can switch to signing in and back', async () => {
    const user = userEvent.setup()
    await renderRoute({ history: ['/login'] })

    await user.click(screen.getByRole('button', { name: '免费注册' }))
    await signUpShown()
    await user.click(within(signUp()).getByRole('button', { name: '返回登录' }))
    await formShown()

    await user.click(within(signIn()).getByRole('button', { name: '创建账号' }))
    expect(await screen.findByRole('dialog', { name: '创建账号' })).toBeInTheDocument()
  })
})

describe('AuthPage · sign-up', () => {
  it('asks for letters and digits in a password, as the backend does [C-14→M103]', async () => {
    const { bodies } = serveRegister(() => respondWith('auth/me.ok'))
    await renderRoute({ history: ['/register'] })
    await signUpShown()

    await fillSignUp({ username: 'analyst', password: 'onlyletters', confirm: 'onlyletters' })

    expect(within(signUp()).getByText('密码需同时包含字母与数字')).toBeInTheDocument()
    expect(bodies).toEqual([])
  })

  it('opens on /register and checks every field before sending anything', async () => {
    const { bodies } = serveRegister(() => respondWith('auth/me.ok'))
    await renderRoute({ history: ['/register'] })
    await signUpShown()
    expect(document.title).toBe('注册 · CryptoGuard')

    await fillSignUp({ username: 'ab', email: 'not-an-email', password: '123', confirm: '456' })

    const form = within(signUp())
    expect(form.getByText('用户名需为 3–20 个字符')).toBeInTheDocument()
    expect(form.getByText('邮箱格式不正确')).toBeInTheDocument()
    expect(form.getByText('密码需为 8–20 个字符')).toBeInTheDocument()
    expect(form.getByText('两次输入的密码不一致')).toBeInTheDocument()
    expect(form.getByRole('textbox', { name: '用户名' })).toHaveFocus()
    expect(bodies).toEqual([])
  })

  it('names what is missing when the form is sent empty', async () => {
    serveRegister(() => respondWith('auth/me.ok'))
    await renderRoute({ history: ['/register'] })
    await signUpShown()

    await fillSignUp({})

    const form = within(signUp())
    expect(form.getByText('请输入用户名')).toBeInTheDocument()
    expect(form.getByText('请输入密码')).toBeInTheDocument()
    expect(form.getByText('请再次输入密码')).toBeInTheDocument()
  })

  it('checks a field when it loses focus and clears the error once it is edited', async () => {
    const user = userEvent.setup()
    await renderRoute({ history: ['/register'] })
    await signUpShown()
    const username = within(signUp()).getByRole('textbox', { name: '用户名' })

    await user.type(username, 'ab')
    await user.tab()
    expect(within(signUp()).getByText('用户名需为 3–20 个字符')).toBeInTheDocument()

    await user.type(username, 'c')
    expect(within(signUp()).queryByText('用户名需为 3–20 个字符')).not.toBeInTheDocument()
  })

  it('creates the account with a 20-character password and no email, then offers sign-in with the new username', async () => {
    const { bodies } = serveRegister(() => respondWith('auth/me.ok'))
    await renderRoute({ history: ['/register'] })
    await signUpShown()
    const password = 'Secret#1234-567890ab'

    await fillSignUp({ username: ' analyst ', password, confirm: password })

    await formShown()
    expect(bodies).toEqual([{ username: 'analyst', password, displayName: 'analyst' }])
    expect(within(signIn()).getByRole('status')).toHaveTextContent('账号 analyst 已创建，请登录。')
    expect(usernameField()).toHaveValue('analyst')
  })

  it('sends the email when one is given and shows how varied the password is', async () => {
    const { bodies } = serveRegister(() => respondWith('auth/me.ok'))
    await renderRoute({ history: ['/register'] })
    await signUpShown()
    const user = userEvent.setup()
    const password = within(signUp()).getByLabelText('密码')

    await user.type(password, 'abcde')
    expect(within(signUp()).getByText('强度：弱')).toBeInTheDocument()
    await user.type(password, 'FGHIJ1!')
    expect(within(signUp()).getByText('强度：强')).toBeInTheDocument()
    await user.clear(password)

    await fillSignUp({ username: 'ops-zhang', email: 'zhang@example.com', password: 'secret12', confirm: 'secret12' })

    await formShown()
    expect(bodies).toEqual([
      { username: 'ops-zhang', password: 'secret12', displayName: 'ops-zhang', email: 'zhang@example.com' },
    ])
  })

  it('shows the reason the backend gives when it refuses the account, and stays on the form', async () => {
    serveRegister(() => HttpResponse.json({ code: 400, message: '用户名已存在' }, { status: 400 }))
    await renderRoute({ history: ['/register'] })
    await signUpShown()

    await fillSignUp({ username: 'analyst', password: 'secret12', confirm: 'secret12' })

    expect(await within(signUp()).findByRole('alert')).toHaveTextContent('用户名已存在')
    expect(screen.queryByRole('dialog', { name: '登录' })).not.toBeInTheDocument()
  })

  it('sends a tab that already holds a token on from /register to /dashboard', async () => {
    serveWorkspaceShell()
    const { router, platform } = await renderRoute({ history: ['/elsewhere'] })
    platform.session.signIn('access-token-for-analyst', 7, platform.session.revision())

    router.history.push('/register')

    await waitFor(() => expect(router.state.location.pathname).toBe('/dashboard'))
  })
})

describe('AuthPage · sign-up · lengths, submitting and late results', () => {
  it.each([
    ['U+0085', 'Abc\u00851234'],
    ['U+2028', 'Abc\u20281234'],
    ['U+2029', 'Abc\u20291234'],
  ])('explains why a password with a pasted %s line break cannot be submitted', async (_codePoint, value) => {
    const user = userEvent.setup()
    const { bodies } = serveRegister(() => respondWith('auth/me.ok'))
    await renderRoute({ history: ['/register'] })
    await signUpShown()
    const form = within(signUp())
    const password = form.getByLabelText('密码')
    const confirm = form.getByLabelText('确认密码')

    await user.type(form.getByRole('textbox', { name: '用户名' }), 'analyst')
    await user.click(password)
    await user.paste(value)
    await user.click(confirm)
    await user.paste(value)
    expect(password).toHaveValue(value)
    expect(confirm).toHaveValue(value)
    await user.click(form.getByRole('button', { name: '创建账号' }))

    await settle()
    expect(bodies).toEqual([])
    expect(password).toHaveAccessibleDescription('密码不能包含换行字符')
    expect(password).toHaveFocus()
  })

  it('keeps a pasted password whole and refuses it when it is too long, sending nothing [A-S7-31→M69]', async () => {
    const user = userEvent.setup()
    const { bodies } = serveRegister(() => respondWith('auth/me.ok'))
    await renderRoute({ history: ['/register'] })
    await signUpShown()
    const form = within(signUp())
    const long = 'Aa1!'.repeat(6) + 'x'

    await user.type(form.getByRole('textbox', { name: '用户名' }), 'analyst')
    await user.click(form.getByLabelText('密码'))
    await user.paste(long)
    await user.click(form.getByLabelText('确认密码'))
    await user.paste(long)
    await user.click(form.getByRole('button', { name: '创建账号' }))

    expect(form.getByLabelText('密码')).toHaveValue(long)
    expect(form.getByText('密码需为 8–20 个字符')).toBeInTheDocument()
    await settle()
    expect(bodies).toEqual([])
  })

  it('sends one request however often the form is sent while it is creating the account [A-S7-32]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const { bodies } = serveRegister(async () => {
      await gate.promise
      return respondWith('auth/me.ok')
    })
    await renderRoute({ history: ['/register'] })
    await signUpShown()

    await fillSignUp({ username: 'analyst', password: 'secret12', confirm: 'secret12' })
    const pending = await within(signUp()).findByRole('button', { name: '正在创建…' })
    expect(pending).toBeDisabled()
    await user.click(pending)
    await user.type(within(signUp()).getByLabelText('确认密码'), '{Enter}')
    await settle()
    expect(bodies).toHaveLength(1)

    gate.resolve()
    await formShown()
    expect(bodies).toHaveLength(1)
  })

  it('says nothing about the new account once the dialog was closed before it was created [A-S7-30]', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    let answered = false
    serveRegister(async () => {
      await gate.promise
      answered = true
      return respondWith('auth/me.ok')
    })
    await renderRoute({ history: ['/register'] })
    await signUpShown()
    await fillSignUp({ username: 'analyst', password: 'secret12', confirm: 'secret12' })
    await within(signUp()).findByRole('button', { name: '正在创建…' })

    await user.keyboard('{Escape}')
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    gate.resolve()
    await vi.waitFor(() => expect(answered).toBe(true))
    await settle()

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '登录' }))
    await formShown()
    expect(within(signIn()).queryByRole('status')).not.toBeInTheDocument()
    expect(usernameField()).toHaveValue('')
  })

  it('shows nothing after the page is unmounted while the account was being created [A-S7-30] [A-S7-31→M69]', async () => {
    const gate = deferred()
    let answered = false
    serveRegister(async () => {
      await gate.promise
      answered = true
      return HttpResponse.json({ code: 400, message: '用户名已存在' }, { status: 400 })
    })
    const { unmount } = await renderRoute({ history: ['/register'] })
    await signUpShown()
    await fillSignUp({ username: 'analyst', password: 'secret12', confirm: 'secret12' })
    await within(signUp()).findByRole('button', { name: '正在创建…' })

    unmount()
    gate.resolve()
    await vi.waitFor(() => expect(answered).toBe(true))
    await settle()

    expect(document.body.textContent).toBe('')
  })
})

describe('AuthPage · no local demo', () => {
  it('offers no local demo: sent here after another tab changed the session, the only way on is to sign in, and nothing is renewed [A-S7-06→M29] [A-S7-23→M29] [A-S7-35→M29]', async () => {
    let renewals = 0
    server.use(
      http.post('/api/auth/refresh', () => {
        renewals += 1
        return respondWith('auth/refresh.ok')
      }),
    )
    serveLogin(() => respondWith('auth/login.ok'))
    serveWorkspaceShell()
    const { router, platform } = await renderRoute({
      history: ['/login?reason=session-changed&redirect=%2Fdashboard'],
    })
    await formShown()
    await settle()

    expect(screen.queryByText(/演示/)).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /演示|demo/i })).not.toBeInTheDocument()
    expect(renewals).toBe(0)
    expect(platform.session.token()).toBeUndefined()

    await fillAndSubmit()

    await waitFor(() => expect(router.state.location.pathname).toBe('/dashboard'))
    expect(platform.session.token()).toBe('access-token-for-analyst')
    expect(renewals).toBe(0)
  })
})
