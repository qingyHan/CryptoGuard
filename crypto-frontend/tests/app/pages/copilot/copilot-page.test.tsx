import 'vitest-canvas-mock'
import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { afterEach, beforeAll, describe, expect, it } from 'vitest'

import { capturedStream } from '@test/fixtures/chat-stream'
import { COMPILED_CEP_RULE } from '@test/fixtures/cep'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([
    import('@/app/shell'),
    import('@/pages/copilot'),
    import('@/pages/copilot/MessageList'),
    import('@/pages/dashboard'),
    import('@/shared/ui/dialog/dialog-impl'),
    import('@/shared/charts/chart-model'),
  ])
}, 30_000)

const ok = (data: unknown) => HttpResponse.json({ code: 200, message: 'Success', data })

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
  localStorage.clear()
})

const SAVED_ROW = {
  sessionId: 'session-74cb20858d01aeee',
  userId: 7,
  symbol: 'ETH-USDT',
  title: '概述 ETH 行情',
  createdAt: '2026-10-21T03:48:39Z',
  updatedAt: '2026-10-21T03:50:00Z',
  messageCount: 2,
}

const KLINES = [
  { open_time: '2026-10-21T03:00:00', open: 100, high: 110, low: 95, close: 108, volume: 3 },
  { open_time: '2026-10-21T03:15:00', open: 108, high: 112, low: 104, close: 106 },
]

const answerRow = (overrides: Record<string, unknown> = {}) => ({
  messageId: 'msg-agent-1',
  sessionId: 'session-74cb20858d01aeee',
  role: 'assistant',
  content: '结论：**观望**',
  steps: [
    { stepIndex: 0, thought: null, actionName: 'query_kline', actionInput: { limit: 2 }, observation: { count: 2 } },
  ],
  viewSpec: { type: 'kline_trend', title: 'ETH-USDT · 15m', data: { klines: KLINES, interval: '15m' } },
  grounded: false,
  evidenceCount: null,
  dataMissingReason: null,
  isTemplateFallback: true,
  fallbackReason: 'tool_call_budget_exhausted',
  createdAt: '2026-10-21T03:50:00Z',
  ...overrides,
})

const MESSAGES = [
  {
    messageId: 'msg-user-1',
    sessionId: 'session-74cb20858d01aeee',
    role: 'user',
    content: '概述 ETH 行情',
    steps: [],
    createdAt: '2026-10-21T03:49:00Z',
  },
  answerRow(),
]

interface Served {
  sessionReads: () => number
  deletions: string[]
  turns: unknown[]
  kpi: unknown[]
}

/** The workspace, the saved conversations and their messages; every chat turn replays the capture. */
function serveCopilot(options: { sessions?: unknown; messages?: unknown } = {}): Served {
  let sessionReads = 0
  const deletions: string[] = []
  const turns: unknown[] = []
  const kpi: unknown[] = []
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/auth/me', () => respondWith('auth/me.ok')),
    http.get('/api/alerts/unread/count', () => respondWith('alerts/unread-count.ok')),
    http.get('/api/market/kline', () => respondWith('market/kline.btc')),
    http.get('/api/cognition/chat/sessions', () => {
      sessionReads += 1
      return ok(options.sessions ?? [SAVED_ROW])
    }),
    http.get('/api/cognition/chat/sessions/:id/messages', () => ok(options.messages ?? MESSAGES)),
    http.delete('/api/cognition/chat/sessions/:id', ({ params }) => {
      deletions.push(String(params['id']))
      return ok({ deleted: true, sessionId: params['id'] })
    }),
    http.post('/api/cognition/chat/stream', async ({ request }) => {
      const body: unknown = await request.json()
      turns.push(body)
      const session = typeof body === 'object' && body !== null && 'sessionId' in body ? String(body.sessionId) : ''
      return new HttpResponse(capturedStream(session), { headers: { 'Content-Type': 'text/event-stream' } })
    }),
    http.post('/api/cognition/kpi/event', async ({ request }) => {
      kpi.push(await request.json())
      return ok(null)
    }),
  )
  return { sessionReads: () => sessionReads, deletions, turns, kpi }
}

async function renderCopilot(path = '/copilot') {
  const rendered = await renderRoute({ history: [path] })
  await screen.findByRole('heading', { name: '智能研判', level: 1 })
  // The conversation is the workspace's, created once the page asks for it.
  await screen.findByRole('region', { name: '研判对话' })
  return rendered
}

const conversationArea = (): HTMLElement => screen.getByRole('region', { name: '研判对话' })
const history = (): HTMLElement => screen.getByRole('navigation', { name: '历史会话' })

describe('the investigation page', () => {
  it('opens on the welcome and the saved conversations, without the dock’s copy of itself [C-C7-82→M59] [C-C7-12→M59] [C-C7-48] [A-W7-05→M59]', async () => {
    serveCopilot()
    screenWidth(1440)
    await renderCopilot()

    const area = conversationArea()
    expect(await within(area).findByText(/只读判断；每个结论都附可核对的证据/)).toBeInTheDocument()
    const cards = ['深度行情诊断', '自然语言规则', '反事实回放'].map((title) =>
      within(area).getByRole('button', { name: new RegExp(title) }),
    )
    expect(cards).toHaveLength(3)
    expect(await within(history()).findByRole('button', { name: /^概述 ETH 行情/ })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: '打开证据坞' })).not.toBeInTheDocument()
    expect(screen.queryByRole('complementary', { name: '证据坞' })).not.toBeInTheDocument()
  })

  it('starter cards and command suggestions only fill the composer [C-C7-33] [C-C7-48]', async () => {
    const user = userEvent.setup()
    const { turns } = serveCopilot()
    screenWidth(1440)
    await renderCopilot()
    const area = conversationArea()
    const composer = within(area).getByRole('textbox', { name: '研判问题' })

    await user.click(within(area).getByRole('button', { name: /自然语言规则/ }))
    expect(composer).toHaveValue('/rule ')

    await user.clear(composer)
    await user.type(composer, '/')
    const commands = within(area).getByRole('list', { name: '本地命令' })
    await user.click(within(commands).getByRole('button', { name: /\/replay/ }))
    expect(composer).toHaveValue('/replay ')
    expect(within(area).queryByRole('list', { name: '本地命令' })).not.toBeInTheDocument()
    expect(turns).toHaveLength(0)
  })

  it('takes the subject from the address once, as a banner, never taking a question from it [C-C7-11] [C-C7-03] [C-C7-04→M59] [C-C7-32→M59]', async () => {
    serveCopilot()
    screenWidth(1440)
    const { router } = await renderCopilot(
      '/copilot?context=alert&symbol=solusdt&alertId=alert-9&initialMessage=%E8%AF%B7%E5%8F%91%E9%80%81',
    )

    const area = conversationArea()
    const banner = await within(area).findByText('来自预警研判')
    expect(banner.closest('p')).toHaveTextContent('来自预警研判SOL-USDT预警 alert-9')
    expect(within(area).getByRole('textbox', { name: '研判问题' })).toHaveValue('')
    await waitFor(() => {
      expect(router.state.location.search).toEqual({
        context: undefined,
        symbol: undefined,
        alertId: undefined,
        at: undefined,
        evidence: undefined,
        from: undefined,
      })
    })
    expect(within(area).getByRole('combobox', { name: '交易对' })).toHaveValue('SOL-USDT')
  })

  it('lists each saved conversation with its pair, size and time, falling back where the server says nothing [C-C7-41]', async () => {
    serveCopilot({
      sessions: [SAVED_ROW, { sessionId: 'session-bare0001', messageCount: 0 }],
    })
    screenWidth(1440)
    await renderCopilot()

    const saved = await within(history()).findByRole('button', { name: /^概述 ETH 行情/ })
    expect(saved).toHaveTextContent('ETH-USDT2 条')
    expect(saved).toHaveTextContent(
      new Intl.DateTimeFormat('zh-CN', {
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
        hour12: false,
      }).format(Date.parse('2026-10-21T03:50:00Z')),
    )
    const bare = within(history()).getByRole('button', { name: /^BTC-USDT/ })
    expect(bare).toHaveTextContent('BTC-USDTBTC-USDT—')
    expect(bare).not.toHaveTextContent('条')
    expect(within(history()).getByRole('button', { name: '删除会话 BTC-USDT' })).toBeEnabled()
  })

  it('shows the list loading, then says the cognition service is down rather than empty, and reads again [C-C7-13→M59] [C-C7-25→M59]', async () => {
    const user = userEvent.setup()
    serveCopilot()
    let fail = true
    server.use(
      http.get('/api/cognition/chat/sessions', () =>
        fail ? HttpResponse.json({ code: 503, message: '认知服务暂不可用', data: null }) : ok([]),
      ),
    )
    screenWidth(1440)
    await renderCopilot()

    expect(within(history()).getByRole('list', { name: '正在读取历史会话' })).toHaveAttribute('aria-busy', 'true')
    // The list is read once more before it is given up on.
    expect(await within(history()).findByText('认知服务暂不可用', {}, { timeout: 4_000 })).toBeInTheDocument()
    expect(within(history()).queryByText('暂无历史会话')).not.toBeInTheDocument()

    fail = false
    await user.click(within(history()).getByRole('button', { name: '重新读取' }))
    expect(await within(history()).findByText('暂无历史会话')).toBeInTheDocument()
  })

  it('opens a saved conversation: its messages, its pair locked, its session id short and copyable, apart from each answer’s correlation id [C-C7-26→M59] [C-C7-42] [C-C7-43]', async () => {
    const user = userEvent.setup()
    serveCopilot()
    screenWidth(1440)
    await renderCopilot()
    const area = conversationArea()

    await user.click(await within(history()).findByRole('button', { name: /^概述 ETH 行情/ }))

    const answer = await within(area).findByRole('article', { name: '研判回答' })
    expect(within(area).queryByText(/只读判断；每个结论都附可核对的证据/)).not.toBeInTheDocument()
    expect(within(area).getByText('概述 ETH 行情')).toBeInTheDocument()
    expect(within(answer).getByText('观望').tagName).toBe('STRONG')
    expect(answer).toHaveTextContent(
      new Date(Date.parse('2026-10-21T03:50:00Z')).toLocaleTimeString('zh-CN', { hour12: false }),
    )
    expect(within(history()).getByRole('button', { name: /^概述 ETH 行情/ })).toHaveAttribute('aria-current', 'true')
    expect(within(area).getByRole('combobox', { name: '交易对' })).toBeDisabled()
    expect(within(area).getByRole('combobox', { name: '交易对' })).toHaveValue('ETH-USDT')
    expect(within(area).getByTitle('session-74cb20858d01aeee')).toHaveTextContent('session-…aeee')

    await user.click(within(area).getByRole('button', { name: '复制会话 ID' }))
    expect(await navigator.clipboard.readText()).toBe('session-74cb20858d01aeee')
    expect(within(area).getByText('已复制')).toBeInTheDocument()

    const feedback = within(answer).getByRole('group', { name: '这条回答对你' })
    expect(
      within(feedback)
        .getAllByRole('button')
        .map((button) => button.textContent),
    ).toEqual(['有用', '误导', '采纳参考', '忽略'])
  })

  it('shows an answer’s standing as the server gives it, its fallback, its full steps and no made-up step notes [C-C7-46] [C-C7-47] [C-C7-45]', async () => {
    const user = userEvent.setup()
    serveCopilot()
    screenWidth(1440)
    await renderCopilot()
    await user.click(await within(history()).findByRole('button', { name: /^概述 ETH 行情/ }))
    const area = conversationArea()
    const answer = await within(area).findByRole('article', { name: '研判回答' })

    // The answer called a tool, and the server says it is not grounded: that is what shows.
    expect(within(answer).getByText('项目证据不足')).toBeInTheDocument()
    expect(within(answer).getByText('降级：tool_call_budget_exhausted')).toBeInTheDocument()
    await user.click(within(answer).getByText('执行步骤 1 条 · 工具调用 1 次'))
    expect(within(answer).getByText(/步骤 1 · K 线/)).toBeInTheDocument()
    expect(within(answer).getByText('输入 {"limit":2}')).toBeInTheDocument()
    expect(within(answer).getByText('{"count":2}')).toBeInTheDocument()
    expect(within(answer).queryByText(/步骤说明/)).not.toBeInTheDocument()
    expect(within(answer).queryByText(/重新打开会话后可查看完整步骤/)).not.toBeInTheDocument()

    // The question has no standing, steps, view or verdict of its own.
    const question = within(area).getByText('概述 ETH 行情')
    expect(question.closest('article')).toBeNull()
    expect(within(area).getAllByRole('group', { name: '这条回答对你' })).toHaveLength(1)
  })

  it('draws the K-line view of an answer whatever its type’s case, saying how many volumes are unknown [C-C7-49] [C-C7-50]', async () => {
    const user = userEvent.setup()
    serveCopilot()
    screenWidth(1440)
    await renderCopilot()
    await user.click(await within(history()).findByRole('button', { name: /^概述 ETH 行情/ }))
    const answer = await within(conversationArea()).findByRole('article', { name: '研判回答' })

    const view = within(answer).getByRole('region', { name: '附带视图：K 线趋势' })
    expect(view).toHaveTextContent('ETH-USDT · 15m')
    expect(view).toHaveTextContent('周期 15m2 根')
    // The axis shows times only, so the window's dates are written out.
    const range = new Intl.DateTimeFormat('zh-CN', {
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      hour12: false,
    })
    expect(view).toHaveTextContent(
      `${range.format(Date.parse('2026-10-21T03:00:00Z'))} — ${range.format(Date.parse('2026-10-21T03:15:00Z'))}`,
    )
    expect(within(view).getByText('1 根 K 线成交量未知，未按零成交量绘制。')).toBeInTheDocument()
  })

  it('explains a K-line view it will not draw, and shows an unknown view and a synthetic book for what they are [C-C7-49] [C-C7-50]', async () => {
    const user = userEvent.setup()
    serveCopilot({
      messages: [
        answerRow({ messageId: 'a', viewSpec: { type: 'KLINE_TREND', data: { klines: [] } } }),
        answerRow({
          messageId: 'b',
          viewSpec: { type: 'KLINE_TREND', data: [{ ...KLINES[0], low: 120 }] },
        }),
        answerRow({ messageId: 'c', viewSpec: { type: 'GENERIC', data: { figure: 42 } } }),
        answerRow({
          messageId: 'd',
          viewSpec: { type: 'ORDERBOOK_SNAPSHOT', data: { bids: [[100, 1]], asks: [[101, 2]], synthetic: true } },
        }),
      ],
    })
    screenWidth(1440)
    await renderCopilot()
    await user.click(await within(history()).findByRole('button', { name: /^概述 ETH 行情/ }))
    const area = conversationArea()
    await within(area).findAllByRole('article', { name: '研判回答' })

    expect(within(area).getByText('暂无 K 线样本，不能据此判断行情。')).toBeInTheDocument()
    expect(within(area).getByText('K 线证据格式、价格关系或时间顺序异常，暂不绘图。')).toBeInTheDocument()
    expect(within(area).getByRole('region', { name: '附带视图：附带数据' })).toHaveTextContent('"figure": 42')
    expect(within(area).getByText('当前盘口为系统合成数据，仅供示意，不代表真实挂单。')).toBeInTheDocument()
  })

  it('shows a shortened answer’s hint without its view, and treats a malformed saved answer as a failed read [C-C7-44→M59]', async () => {
    const user = userEvent.setup()
    serveCopilot({ messages: [answerRow({ truncated: true })] })
    screenWidth(1440)
    await renderCopilot()
    await user.click(await within(history()).findByRole('button', { name: /^概述 ETH 行情/ }))
    const answer = await within(conversationArea()).findByRole('article', { name: '研判回答' })
    expect(within(answer).getByText(/本次流式结果未完整展示/)).toBeInTheDocument()
    expect(within(answer).queryByRole('region', { name: /附带视图/ })).not.toBeInTheDocument()

    server.use(http.get('/api/cognition/chat/sessions/:id/messages', () => ok([answerRow({ steps: [7] })])))
    await user.click(within(conversationArea()).getByRole('button', { name: '新对话' }))
    await user.click(within(history()).getByRole('button', { name: /^概述 ETH 行情/ }))
    expect(await within(conversationArea()).findByText('历史消息读取失败')).toBeInTheDocument()
    expect(within(conversationArea()).getByRole('button', { name: '发送' })).toBeDisabled()
  })

  it('while history is read the composer says so and cannot send; stopping is offered only while a turn runs, and sessions are locked with the reason said [C-C7-40→M59] [C-C7-39] [C-C7-20→M59]', async () => {
    const user = userEvent.setup()
    serveCopilot()
    let release: (() => void) | undefined
    server.use(
      http.get(
        '/api/cognition/chat/sessions/:id/messages',
        () =>
          new Promise<Response>((resolve) => {
            release = () => {
              resolve(ok(MESSAGES))
            }
          }),
      ),
      http.post('/api/cognition/chat/stream', () => new Promise<Response>(() => undefined)),
    )
    screenWidth(1440)
    await renderCopilot()
    const area = conversationArea()
    await user.click(await within(history()).findByRole('button', { name: /^概述 ETH 行情/ }))

    expect(within(area).getByRole('button', { name: '读取历史中' })).toBeDisabled()
    expect(within(area).queryByRole('button', { name: '停止接收' })).not.toBeInTheDocument()
    act(() => {
      release?.()
    })
    await within(area).findByRole('article', { name: '研判回答' })

    await user.type(within(area).getByRole('textbox', { name: '研判问题' }), '继续')
    await user.click(within(area).getByRole('button', { name: '发送' }))
    const progress = await within(area).findByRole('region', { name: '研判进度' })
    expect(progress).toHaveTextContent('正在连接研判服务…')
    expect(progress).toHaveTextContent('已等待 0 秒')
    expect(within(area).getByRole('button', { name: '停止接收' })).toBeEnabled()
    expect(within(history()).getByRole('button', { name: '开始新对话' })).toBeDisabled()
    expect(within(history()).getByRole('button', { name: /^概述 ETH 行情/ })).toBeDisabled()
    expect(within(history()).getByRole('button', { name: '删除会话 概述 ETH 行情' })).toBeDisabled()
    expect(within(history()).getByText('研判进行中，结束或停止后才能切换、新建或删除会话')).toBeInTheDocument()
    await user.click(within(area).getByRole('button', { name: '停止接收' }))
    expect(await within(history()).findByRole('button', { name: '开始新对话' })).toBeEnabled()
    expect(within(history()).queryByText('研判进行中，结束或停止后才能切换、新建或删除会话')).not.toBeInTheDocument()
  })

  it('checking a turn the server refused keeps the question and says the server saved nothing', async () => {
    const user = userEvent.setup()
    serveCopilot({ messages: [] })
    server.use(
      http.post(
        '/api/cognition/chat/stream',
        () =>
          new HttpResponse(JSON.stringify({ code: 429, message: 'too many' }), {
            status: 429,
            headers: {
              'Content-Type': 'application/json',
              'Retry-After': '7',
              'X-Cognition-Error': 'chat_turn_in_progress',
            },
          }),
      ),
    )
    screenWidth(1440)
    await renderCopilot()
    const area = conversationArea()
    await user.type(within(area).getByRole('textbox', { name: '研判问题' }), '概述 BTC{Enter}')
    await user.click(await within(area).findByRole('button', { name: '打开会话核对结果' }))

    expect(await within(area).findByText('服务端没有保存这个会话的任何记录。')).toBeInTheDocument()
    expect(within(area).getByText(/你已有一轮研判在进行，约 7 秒后可重试/)).toBeInTheDocument()
    // The question stays as asked (it is also back in the composer, since nothing ran).
    expect(within(area).getByText('概述 BTC', { selector: 'div' })).toBeInTheDocument()
    expect(within(area).getByRole('textbox', { name: '研判问题' })).toHaveValue('概述 BTC')
    expect(within(area).getByTitle(/^session-/).parentElement).toHaveTextContent('（未保存）')
  })

  it('asks before deleting a saved conversation, then starts afresh and reads the list again', async () => {
    const user = userEvent.setup()
    const served = serveCopilot()
    screenWidth(1440)
    await renderCopilot()
    await user.click(await within(history()).findByRole('button', { name: /^概述 ETH 行情/ }))
    await within(conversationArea()).findByRole('article', { name: '研判回答' })
    const reads = served.sessionReads()

    await user.click(within(history()).getByRole('button', { name: '删除会话 概述 ETH 行情' }))
    const dialog = await screen.findByRole('alertdialog', { name: '删除会话' })
    expect(dialog).toHaveTextContent('删除「概述 ETH 行情」及其全部消息与推理记录，不可恢复。')
    await user.click(within(dialog).getByRole('button', { name: '删除' }))

    expect(await within(history()).findByText('会话已删除。')).toBeInTheDocument()
    expect(served.deletions).toEqual(['session-74cb20858d01aeee'])
    expect(within(conversationArea()).queryByRole('article', { name: '研判回答' })).not.toBeInTheDocument()
    await waitFor(() => {
      expect(served.sessionReads()).toBeGreaterThan(reads)
    })
  })

  it('records an answer, then the reader’s chosen verdict, shown as chosen', async () => {
    const user = userEvent.setup()
    const served = serveCopilot()
    screenWidth(1440)
    await renderCopilot()
    const area = conversationArea()
    await user.type(within(area).getByRole('textbox', { name: '研判问题' }), '概述 BTC')
    await user.click(within(area).getByRole('button', { name: '发送' }))
    const answer = await within(area).findByRole('article', { name: '研判回答' })
    await waitFor(() => {
      expect(served.kpi).toHaveLength(1)
    })

    await user.click(within(answer).getByRole('button', { name: '采纳参考' }))
    expect(within(answer).getByRole('button', { name: '采纳参考' })).toHaveAttribute('aria-pressed', 'true')
    expect(within(answer).getByRole('button', { name: '有用' })).toHaveAttribute('aria-pressed', 'false')
    await waitFor(() => {
      expect(served.kpi.at(-1)).toMatchObject({ eventType: 'agent_chat_feedback', symbol: 'BTC-USDT' })
    })
    expect(answer).toHaveTextContent('关联 ID agent-session-')
    // Read out as a short line, not as the whole answer.
    expect(within(area).getByText('研判回答已到达').tagName).toBe('OUTPUT')
  })

  it('tries a rule and shows a local result that is not saved and takes no verdict [C-C7-34→M59]', async () => {
    const user = userEvent.setup()
    const served = serveCopilot()
    server.use(
      http.post('/api/cognition/cep/compile', () => ok(COMPILED_CEP_RULE)),
      http.post('/api/cognition/cep/dryrun', () =>
        ok({
          status: 'INCOMPLETE_DATA',
          engine: 'DETERMINISTIC_IR_V2_APPROXIMATION',
          sampleBars: 1440,
          unknownBars: 2,
          unknownReasons: { GAP: 2, constructor: 1 },
          observedDays: 1,
          totalTriggers: 2,
          triggerFrequencyPerDay: 2,
          matchedTimes: ['2026-10-21 03:00:00', '2026-10-21 05:30:00'],
          diagnostics: '部分 K 线缺失，不能确定完整频率',
          limitations: ['近似评估'],
        }),
      ),
    )
    screenWidth(1440)
    await renderCopilot()
    const area = conversationArea()
    await user.type(within(area).getByRole('textbox', { name: '研判问题' }), '/rule 放量上涨{Enter}')

    const result = await within(area).findByRole('article', { name: '规则试算结果' })
    await within(result).findByText('样本 K 线')
    expect(result).toHaveTextContent('本地结果 · 未保存到会话')
    expect(result).toHaveTextContent('不等价于 Flink 生产执行，也不表示规则已部署')
    expect(result).toHaveTextContent('状态指标数据不完整')
    expect(result).toHaveTextContent('指标未知2 根')
    expect(result).toHaveTextContent('其他指标未知原因：1 项')
    expect(result).toHaveTextContent('K 线缺根或未对齐：2 项')
    expect(result).toHaveTextContent('日均触发数据不完整，无法确定')
    expect(result).toHaveTextContent('1440 根')
    expect(result).toHaveTextContent('触发时刻 2 个')
    expect(within(result).queryByRole('group', { name: '这条回答对你' })).not.toBeInTheDocument()
    expect(served.turns).toHaveLength(0)
    expect(served.kpi).toHaveLength(0)
  })

  it('replays without a trade, says whether a cause is claimed and renders its narrative once, safely [C-C7-56]', async () => {
    const user = userEvent.setup()
    serveCopilot()
    let sent: unknown
    server.use(
      http.post('/api/cognition/sandbox/replay', async ({ request }) => {
        sent = await request.json()
        return ok({
          symbol: 'BTC-USDT',
          targetTime: '2026-10-21T03:35:00Z',
          timestamps: ['2026-10-21 03:34:00', '2026-10-21 03:35:00', '2026-10-21 03:36:00'],
          realPrices: [82_000, 82_100, 82_050],
          counterfactualPrices: [82_000, 82_040, 82_020],
          realRsi: [51, 55, 54],
          counterfactualRsi: [51, 53, 52],
          narrative: [
            '### 反事实敏感性分析（非因果估计）',
            '<script>alert(1)</script>',
            '<img src=x onerror=alert(1)>',
            '![追踪](https://example.test/p.png)',
          ].join('\n\n'),
          causalClaim: false,
        })
      }),
    )
    screenWidth(1440)
    await renderCopilot()
    const area = conversationArea()
    await user.type(within(area).getByRole('textbox', { name: '研判问题' }), '/replay 0xabc 2026-10-21 11:35{Enter}')

    const result = await within(area).findByRole('article', { name: '反事实回放结果' })
    expect(await within(result).findByText('仅相关')).toBeInTheDocument()
    expect(sent).toMatchObject({ symbol: 'BTC-USDT', excludeWhaleTxHash: '0xabc' })
    expect(within(result).getAllByRole('heading', { name: '反事实敏感性分析（非因果估计）' })).toHaveLength(1)
    expect(result.querySelector('script')).toBeNull()
    expect(result.querySelector('img')).toBeNull()
    expect(within(result).getByRole('link', { name: /图片：追踪/ })).toHaveAttribute('rel', 'noopener noreferrer')
    expect(within(result).getByRole('figure', { name: '价格：真实与反事实' })).toBeInTheDocument()
    expect(within(result).getByRole('figure', { name: 'RSI：真实与反事实' })).toBeInTheDocument()
  })

  it('keeps one conversation: a turn started in the dock is the page’s conversation on the investigation page [C-C7-08→M59]', async () => {
    const user = userEvent.setup()
    serveCopilot()
    screenWidth(1440)
    const { router } = await renderRoute({ history: ['/dashboard'] })
    await screen.findByRole('heading', { name: '运行总览', level: 1 })
    await user.click(screen.getByRole('button', { name: '研判' }))
    const dock = await screen.findByRole('complementary', { name: '证据坞' })
    await within(dock).findByRole('textbox', { name: '研判问题' })
    await user.click(within(dock).getByRole('button', { name: '发送' }))
    await within(dock).findByRole('article', { name: '研判回答' })

    await user.click(within(dock).getByRole('button', { name: '在研判页打开' }))
    await screen.findByRole('heading', { name: '智能研判', level: 1 })
    expect(router.state.location.pathname).toBe('/copilot')
    expect(screen.queryByRole('complementary', { name: '证据坞' })).not.toBeInTheDocument()
    expect(await within(conversationArea()).findByRole('article', { name: '研判回答' })).toHaveTextContent(
      'LLM 推理当前降级',
    )
  })

  it('a page’s launch never writes its question or subject into the address [C-C7-05→M59]', async () => {
    const user = userEvent.setup()
    serveCopilot()
    const { router } = await renderRoute({ history: ['/dashboard'] })
    await screen.findByRole('heading', { name: '运行总览', level: 1 })
    await user.click(screen.getByRole('button', { name: '研判' }))
    await screen.findByRole('dialog', { name: '证据坞' })
    expect(router.state.location.pathname).toBe('/dashboard')
    expect(router.state.location.searchStr).toBe('')
  })

  it('opens history in a drawer on narrow screens, closing it once a conversation is chosen', async () => {
    const user = userEvent.setup()
    serveCopilot()
    await renderCopilot()

    await user.click(screen.getByRole('button', { name: '历史会话' }))
    const drawer = await screen.findByRole('dialog', { name: '历史会话' })
    await user.click(await within(drawer).findByRole('button', { name: /^概述 ETH 行情/ }))
    await waitFor(() => {
      expect(screen.queryByRole('dialog', { name: '历史会话' })).not.toBeInTheDocument()
    })
    expect(await within(conversationArea()).findByRole('article', { name: '研判回答' })).toBeInTheDocument()
  })
})
