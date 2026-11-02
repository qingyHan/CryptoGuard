import 'vitest-canvas-mock'
import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, describe, expect, it } from 'vitest'

import { capturedStream, frameOf } from '@test/fixtures/chat-stream'
import { server } from '@test/msw/server'
import { respondWith } from '@test/msw/samples'
import { renderRoute } from '@test/render-route'

// The shell, the dashboard, the conversation and the dialog are lazy chunks; load them up front so the first test
// does not pay for transforming them inside its own time budget.
beforeAll(async () => {
  await Promise.all([
    import('@/app/shell'),
    import('@/pages/dashboard'),
    import('@/pages/copilot'),
    import('@/shared/ui/dialog/dialog-impl'),
  ])
}, 30_000)

const STREAM = '/api/cognition/chat/stream'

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

/** Serves the session, the pulse strip and the dashboard's chart; the rest comes from the backdrop. */
function serveWorkspace(): void {
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/alerts/unread/count', () => respondWith('alerts/unread-count.ok')),
    http.get('/api/market/kline', () => respondWith('market/kline.btc')),
  )
}

/** The session a chat request names. */
const sessionOf = (body: unknown): string =>
  typeof body === 'object' && body !== null && 'sessionId' in body ? String(body.sessionId) : ''

/** Answers the stream with the captured turn, for whatever session the client made; counts the turns. */
function serveCapturedTurn(): { bodies: unknown[] } {
  const bodies: unknown[] = []
  server.use(
    http.post(STREAM, async ({ request }) => {
      const body: unknown = await request.json()
      bodies.push(body)
      return new HttpResponse(capturedStream(sessionOf(body)), { headers: { 'Content-Type': 'text/event-stream' } })
    }),
  )
  return { bodies }
}

async function renderDashboard() {
  serveWorkspace()
  const rendered = await renderRoute({ history: ['/dashboard'] })
  await screen.findByRole('heading', { name: '运行总览', level: 1 })
  return rendered
}

describe('evidence dock', () => {
  it('opens from the page’s 研判 action with the page’s question in the composer, sending nothing [C-C7-15]', async () => {
    const user = userEvent.setup()
    const { bodies } = serveCapturedTurn()
    await renderDashboard()

    await user.click(screen.getByRole('button', { name: '研判' }))

    const dock = await screen.findByRole('dialog', { name: '证据坞' })
    const composer = await within(dock).findByRole('textbox', { name: '研判问题' })
    expect(composer).toHaveValue('请结合项目运行态、数据新鲜度、质量门禁和当前行情，给出只读风险研判。')
    expect(within(dock).getByText('来自运行总览').closest('p')).toHaveTextContent('来自运行总览BTC-USDT')
    expect(within(dock).getByRole('combobox', { name: '交易对' })).toHaveValue('BTC-USDT')
    expect(bodies).toHaveLength(0)
  })

  it('streams a turn: the live evidence list follows the tools, then the answer with its steps', async () => {
    const user = userEvent.setup()
    const { bodies } = serveCapturedTurn()
    await renderDashboard()
    await user.click(screen.getByRole('button', { name: '研判' }))
    const dock = await screen.findByRole('dialog', { name: '证据坞' })
    await within(dock).findByRole('textbox', { name: '研判问题' })

    await user.click(within(dock).getByRole('button', { name: '发送' }))

    const answer = await within(dock).findByRole('article', { name: '研判回答' })
    expect(answer).toHaveTextContent('LLM 推理当前降级')
    // The capture says the answer rests on 8 pieces of evidence and was shortened for the stream.
    expect(within(answer).getByText('项目证据 8 项')).toBeInTheDocument()
    expect(within(answer).getByText('降级：tool_call_budget_exhausted')).toBeInTheDocument()
    expect(within(answer).getByText(/本次流式结果未完整展示/)).toBeInTheDocument()
    expect(within(answer).queryByText(/附带数据/)).not.toBeInTheDocument()
    expect(within(answer).getByText('执行步骤 12 条 · 工具调用 12 次')).toBeInTheDocument()
    expect(
      within(answer).getByText('实时回答不含工具的输入与返回记录；重新打开会话后可查看完整步骤。'),
    ).toBeInTheDocument()
    expect(bodies).toEqual([
      expect.objectContaining({
        symbol: 'BTC-USDT',
        message: '请结合项目运行态、数据新鲜度、质量门禁和当前行情，给出只读风险研判。',
      }),
    ])
  })

  it('shows the turn under way from the server’s events, and stops receiving on request', async () => {
    const user = userEvent.setup()
    const encoder = new TextEncoder()
    let close: (() => void) | undefined
    server.use(
      http.post(STREAM, async ({ request }) => {
        const body = { sessionId: sessionOf(await request.json()) }
        const stream = new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(
              encoder.encode(
                [
                  frameOf('accepted', 1, { sessionId: body.sessionId }),
                  frameOf('session', 2, { sessionId: body.sessionId, correlationId: 'c-1', symbol: 'BTC-USDT' }),
                  frameOf('step', 3, { stepIndex: 0, status: 'reasoning' }),
                  frameOf('tool_status', 4, { stepIndex: 0, tool: 'query_kline', status: 'started' }),
                  frameOf('tool_status', 5, { stepIndex: 0, tool: 'query_kline', status: 'completed' }),
                  frameOf('evidence', 6, {
                    stepIndex: 0,
                    tool: 'query_kline',
                    provenance: 'DERIVED',
                    source: 'canonical-kline',
                  }),
                  frameOf('tool_status', 7, { stepIndex: 0, tool: 'query_orderbook_snapshot', status: 'started' }),
                  frameOf('tool_status', 8, { stepIndex: 0, tool: 'query_orderbook_snapshot', status: 'failed' }),
                  frameOf('tool_status', 9, { stepIndex: 0, tool: 'query_funding_rate', status: 'started' }),
                ].join(''),
              ),
            )
            close = () => {
              controller.close()
            }
          },
        })
        return new HttpResponse(stream, { headers: { 'Content-Type': 'text/event-stream' } })
      }),
    )
    await renderDashboard()
    await user.click(screen.getByRole('button', { name: '研判' }))
    const dock = await screen.findByRole('dialog', { name: '证据坞' })
    await within(dock).findByRole('textbox', { name: '研判问题' })
    await user.click(within(dock).getByRole('button', { name: '发送' }))

    const tools = await within(dock).findByRole('list', { name: '实时证据清单' })
    await waitFor(() => {
      expect(within(tools).getAllByRole('listitem')).toHaveLength(3)
    })
    const [kline, orderbook, funding] = within(tools).getAllByRole('listitem')
    expect(kline).toHaveTextContent('K 线已形成证据DERIVED · canonical-kline')
    expect(orderbook).toHaveTextContent('盘口快照执行失败')
    expect(funding).toHaveTextContent('资金费率执行中')
    expect(within(dock).getByText('第 1 轮推理与取证')).toBeInTheDocument()
    expect(within(dock).getByRole('button', { name: '新对话' })).toBeDisabled()

    await user.click(within(dock).getByRole('button', { name: '停止接收' }))

    expect(await within(dock).findByText(/已停止接收本次研判/)).toBeInTheDocument()
    expect(within(dock).queryByRole('list', { name: '实时证据清单' })).not.toBeInTheDocument()
    close?.()
  })

  it('does not send while an input method is composing', async () => {
    const user = userEvent.setup()
    const { bodies } = serveCapturedTurn()
    await renderDashboard()
    await user.click(screen.getByRole('button', { name: '研判' }))
    const dock = await screen.findByRole('dialog', { name: '证据坞' })
    const composer = await within(dock).findByRole('textbox', { name: '研判问题' })

    act(() => {
      composer.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', isComposing: true, bubbles: true }))
    })
    expect(bodies).toHaveLength(0)

    await user.type(composer, '{Shift>}{Enter}{/Shift}')
    expect(bodies).toHaveLength(0)

    await user.type(composer, '{Enter}')
    await waitFor(() => {
      expect(bodies).toHaveLength(1)
    })
    await within(dock).findByRole('article', { name: '研判回答' })
  })

  it('keeps the conversation and a turn in flight while the reader moves to another page [C-C7-14] [A-W7-04]', async () => {
    const user = userEvent.setup()
    const encoder = new TextEncoder()
    let finish: (() => void) | undefined
    server.use(
      http.post(STREAM, async ({ request }) => {
        const body = { sessionId: sessionOf(await request.json()) }
        const stream = new ReadableStream<Uint8Array>({
          start(controller) {
            controller.enqueue(encoder.encode(frameOf('accepted', 1, { sessionId: body.sessionId })))
            finish = () => {
              controller.enqueue(
                encoder.encode(
                  [
                    frameOf('delta', 2, { text: '跨页面也收到了结论' }),
                    frameOf('final', 3, { sessionId: body.sessionId }),
                    frameOf('done', 4, { sessionId: body.sessionId }),
                  ].join(''),
                ),
              )
              controller.close()
            }
          },
        })
        return new HttpResponse(stream, { headers: { 'Content-Type': 'text/event-stream' } })
      }),
      http.get('/api/auth/me', () => respondWith('auth/me.ok')),
    )
    screenWidth(1440)
    const { router } = await renderDashboard()
    await user.click(screen.getByRole('button', { name: '研判' }))
    const dock = await screen.findByRole('complementary', { name: '证据坞' })
    await within(dock).findByRole('textbox', { name: '研判问题' })
    await user.click(within(dock).getByRole('button', { name: '发送' }))
    await within(dock).findByText('请求已接收，等待服务端处理…')

    await act(async () => {
      await router.navigate({ to: '/design' })
    })
    await screen.findByRole('heading', { name: '设计走查', level: 1 })
    act(() => {
      finish?.()
    })

    const still = screen.getByRole('complementary', { name: '证据坞' })
    expect(await within(still).findByRole('article', { name: '研判回答' })).toHaveTextContent('跨页面也收到了结论')
    expect(
      within(still).getByText('请结合项目运行态、数据新鲜度、质量门禁和当前行情，给出只读风险研判。'),
    ).toBeInTheDocument()
  })

  it('starts closed, sits beside the page on wide screens, resizes from the keyboard within its range, and remembers the width [C-C7-06→M59] [C-C7-07→M59] [A-W7-06→M52]', async () => {
    const user = userEvent.setup()
    serveCapturedTurn()
    screenWidth(1440)
    await renderDashboard()
    expect(screen.queryByRole('complementary', { name: '证据坞' })).not.toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: '打开证据坞' }))

    const dock = await screen.findByRole('complementary', { name: '证据坞' })
    expect(screen.queryByRole('dialog', { name: '证据坞' })).not.toBeInTheDocument()
    expect(dock).toHaveStyle({ width: '440px' })
    // A slider with its width: the arrow pointing the way the dock grows (left) widens it.
    const handle = within(dock).getByRole('slider', { name: '调整证据坞宽度' })
    expect(handle).toHaveAttribute('aria-valuetext', '440 像素')
    handle.focus()
    await user.keyboard('{ArrowLeft}{ArrowLeft}')
    expect(dock).toHaveStyle({ width: '460px' })
    expect(handle).toHaveAttribute('aria-valuetext', '460 像素')
    await user.keyboard('{ArrowRight}')
    expect(dock).toHaveStyle({ width: '450px' })
    await user.keyboard('{Home}')
    expect(dock).toHaveStyle({ width: '360px' })
    await user.keyboard('{End}')
    expect(dock).toHaveStyle({ width: '560px' })
    expect(localStorage.getItem('cg.dock.width')).toBe('560')

    await user.click(within(dock).getByRole('button', { name: '收起证据坞' }))
    expect(screen.queryByRole('complementary', { name: '证据坞' })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '打开证据坞' })).toHaveAttribute('aria-expanded', 'false')
  })

  it('takes focus into the narrow dock and gives it back on closing [C-C7-09→M59] [A-W7-06→M52]', async () => {
    const user = userEvent.setup()
    serveCapturedTurn()
    await renderDashboard()
    const launch = screen.getByRole('button', { name: '研判' })

    await user.click(launch)
    const dock = await screen.findByRole('dialog', { name: '证据坞' })
    await within(dock).findByRole('textbox', { name: '研判问题' })
    expect(dock).toContainElement(document.activeElement instanceof HTMLElement ? document.activeElement : null)
    await user.click(within(dock).getByRole('button', { name: '收起证据坞' }))
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '证据坞' })).not.toBeInTheDocument()
    })
    expect(launch).toHaveFocus()
  })

  it('beside the page, opening the dock leaves focus with the page [C-C7-09→M59]', async () => {
    const user = userEvent.setup()
    serveCapturedTurn()
    screenWidth(1440)
    await renderDashboard()
    const launch = screen.getByRole('button', { name: '研判' })

    await user.click(launch)
    const dock = await screen.findByRole('complementary', { name: '证据坞' })
    await within(dock).findByRole('textbox', { name: '研判问题' })
    expect(launch).toHaveFocus()
  })
})
