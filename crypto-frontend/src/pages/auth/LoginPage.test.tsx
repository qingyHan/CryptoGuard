import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import type { PlatformOptions } from '@/testing/platform'
import { createSession, type Session } from '@/shared/lib/session'
import { server } from '@/testing/msw/server'
import { respondWith } from '@/testing/msw/samples'
import { renderRoute } from '@/testing/render-route'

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

function usernameField(): HTMLElement {
  return screen.getByRole('textbox', { name: '用户名' })
}

function passwordField(): HTMLElement {
  return screen.getByLabelText('密码')
}

function submitButton(): HTMLElement {
  return screen.getByRole('button', { name: '登录' })
}

async function fillAndSubmit(username = 'analyst', password = 's3cret'): Promise<void> {
  const user = userEvent.setup()
  await user.type(usernameField(), username)
  await user.type(passwordField(), password)
  await user.click(submitButton())
}

/** Lets late network responses and the work they trigger run to completion. */
function settle(ms = 50): Promise<void> {
  return new Promise<void>((resolve) => setTimeout(resolve, ms))
}

describe('LoginPage · form (behaviour 14)', () => {
  it('shows the sign-in heading and the two fields with the autocomplete hints password managers need', async () => {
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })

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

    await user.click(usernameField())
    await user.tab()

    expect(screen.getByText('请输入用户名')).toBeInTheDocument()
    expect(screen.queryByText('请输入密码')).not.toBeInTheDocument()
  })

  it('treats whitespace as empty', async () => {
    const user = userEvent.setup()
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })

    await user.type(usernameField(), '   ')
    await user.type(passwordField(), '  ')
    await user.tab()

    expect(screen.getByText('请输入用户名')).toBeInTheDocument()
    expect(screen.getByText('请输入密码')).toBeInTheDocument()
  })

  it('validates both fields on submit and sends nothing while they are empty', async () => {
    const user = userEvent.setup()
    const { bodies } = serveLogin(() => respondWith('auth/login.ok'))
    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })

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
    await user.click(submitButton())
    expect(screen.getByText('请输入用户名')).toBeInTheDocument()
    expect(screen.getByText('请输入密码')).toBeInTheDocument()

    await user.type(usernameField(), 'a')

    expect(screen.queryByText('请输入用户名')).not.toBeInTheDocument()
    expect(screen.getByText('请输入密码')).toBeInTheDocument()
  })
})

describe('LoginPage · submitting (behaviour 15)', () => {
  it('disables the button and says it is signing in, and a second activation sends nothing more', async () => {
    const user = userEvent.setup()
    const gate = deferred()
    const { bodies } = serveLogin(async () => {
      await gate.promise
      return respondWith('auth/login.ok')
    })
    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })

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

describe('LoginPage · failures (behaviour 16)', () => {
  it('reports wrong credentials inside the form, once, and stays signed out', async () => {
    serveLogin(() => respondWith('auth/login.rejected'))
    const { router, platform } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })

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

    await fillAndSubmit()

    expect(await screen.findByRole('alert')).toHaveTextContent('无法连接服务器，请检查网络后重试')
  })

  it('asks the user to wait after too many attempts', async () => {
    serveLogin(() => HttpResponse.json({ code: 429, message: 'Too Many Requests' }, { status: 429 }))
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })

    await fillAndSubmit()

    expect(await screen.findByRole('alert')).toHaveTextContent('尝试次数过多，请稍后再试')
  })

  it('reports an unavailable service together with its trace id', async () => {
    serveLogin(() =>
      HttpResponse.json(
        { code: 503, message: 'Service Unavailable' },
        { status: 503, headers: { 'X-Trace-Id': 'trace-login-503' } },
      ),
    )
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })

    await fillAndSubmit()

    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent('服务暂时不可用，请稍后再试')
    expect(alert).toHaveTextContent('trace-login-503')
  })

  it('reports a malformed response together with its trace id and does not sign in', async () => {
    serveLogin(() =>
      HttpResponse.json(
        { code: 200, message: '登录成功', data: { accessToken: '', user: ANALYST } },
        { headers: { 'X-Trace-Id': 'trace-login-bad' } },
      ),
    )
    const { router, platform } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })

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

    await fillAndSubmit()

    expect(await screen.findByRole('alert')).toHaveTextContent('账号已被停用，请联系管理员')
  })
})

describe('LoginPage · success (behaviour 17)', () => {
  it('stores the token in the session and replaces the login entry with the requested page', async () => {
    serveLogin(() => respondWith('auth/login.ok'))
    const { router, platform } = await renderRoute({ history: ['/previous', '/login?redirect=%2Falerts'] })

    await fillAndSubmit()

    await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
    expect(platform.session.token()).toBe('access-token-for-analyst')

    router.history.back()
    await waitFor(() => expect(router.state.location.pathname).toBe('/previous'))
  })

  it('keeps the query of the requested page', async () => {
    serveLogin(() => respondWith('auth/login.ok'))
    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts%3Fstatus%3Dopen'] })

    await fillAndSubmit()

    await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
    expect(router.state.location.searchStr).toBe('?status=open')
  })

  it.each([
    ['an address on another site', '/login?redirect=%2F%2Fevil.example.com'],
    ['the login page itself', '/login?redirect=%2Flogin'],
    ['no redirect at all', '/login'],
  ])('goes to /dashboard when the redirect is %s', async (_label, entry) => {
    serveLogin(() => respondWith('auth/login.ok'))
    const { router } = await renderRoute({ history: [entry] })

    await fillAndSubmit()

    await waitFor(() => expect(router.state.location.pathname).toBe('/dashboard'))
  })
})

describe('LoginPage · late results (behaviour 18)', () => {
  it('does not navigate when the page was left before the sign-in finished', async () => {
    const gate = deferred()
    let answered = false
    serveLogin(async () => {
      await gate.promise
      answered = true
      return respondWith('auth/login.ok')
    })
    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })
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

  it('neither navigates nor shows a failure after the page is unmounted', async () => {
    const gate = deferred()
    let answered = false
    serveLogin(async () => {
      await gate.promise
      answered = true
      return respondWith('auth/login.rejected')
    })
    const { router, unmount } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })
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

describe('LoginPage · reason for signing in (behaviour 19)', () => {
  it.each([
    ['session-changed', '其他标签页的登录状态已变更，本页已清空旧会话，请重新登录。'],
    ['signed-out', '你已退出登录。'],
    ['expired', '登录已过期，请重新登录。'],
  ])('explains reason %s and still returns to the requested page afterwards', async (reason, message) => {
    serveLogin(() => respondWith('auth/login.ok'))
    const { router } = await renderRoute({ history: [`/login?reason=${reason}&redirect=%2Falerts`] })

    expect(screen.getByRole('status')).toHaveTextContent(message)

    await fillAndSubmit()

    await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
  })

  it('shows no reason when none or an unknown one is given', async () => {
    await renderRoute({ history: ['/login?reason=hacked&redirect=%2Falerts'] })

    expect(screen.getByRole('heading', { name: '登录' })).toBeInTheDocument()
    expect(screen.queryByText(/其他标签页的登录状态已变更/)).not.toBeInTheDocument()
    expect(screen.queryByText('你已退出登录。')).not.toBeInTheDocument()
    expect(screen.queryByText('登录已过期，请重新登录。')).not.toBeInTheDocument()
    expect(screen.queryByText('hacked')).not.toBeInTheDocument()
  })
})

describe('LoginPage · already signed in (behaviour 19)', () => {
  it('sends a tab that already holds a token on to /dashboard', async () => {
    const { router, platform } = await renderRoute({ history: ['/elsewhere'] })
    platform.session.signIn('access-token-for-analyst', 7, platform.session.revision())

    router.history.push('/login?redirect=%2Falerts')

    await waitFor(() => expect(router.state.location.pathname).toBe('/dashboard'))
  })

  it('does not try to renew the session just to show the login page', async () => {
    let renewals = 0
    server.use(
      http.post('/api/auth/refresh', () => {
        renewals += 1
        return respondWith('auth/refresh.ok')
      }),
    )

    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })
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

describe('LoginPage · submitting trims the username (behaviour 14)', () => {
  it('sends the username without surrounding spaces and the password as typed', async () => {
    const { bodies } = serveLogin(() => respondWith('auth/login.ok'))
    const { router } = await renderRoute({ history: ['/login?redirect=%2Falerts'] })

    await fillAndSubmit('  analyst  ', ' s3cret ')

    await waitFor(() => expect(router.state.location.pathname).toBe('/alerts'))
    expect(bodies).toEqual([{ username: 'analyst', password: ' s3cret ' }])
  })
})

describe('LoginPage · another tab changes the session mid-login (behaviour 16)', () => {
  it.each([
    ['signs in', (other: Session) => other.signIn('other-token', 9, other.revision())],
    ['signs out', (other: Session) => other.signOut()],
  ])('reports that another tab %s and does not sign in', async (_label, change) => {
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

describe('LoginPage · failure without a message (behaviour 16)', () => {
  it('falls back to a generic message when the server gives none', async () => {
    serveLogin(() => HttpResponse.json({ code: 4003, message: '' }))
    await renderRoute({ history: ['/login?redirect=%2Falerts'] })

    await fillAndSubmit()

    expect(await screen.findByRole('alert')).toHaveTextContent('登录失败，请稍后再试')
  })
})
