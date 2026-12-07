import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { beforeAll, describe, expect, it } from 'vitest'

import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/pages/lineage')])
}, 30_000)

type Answer = () => Response | Promise<Response>

const refused = (status: 401 | 403 = 403): Response =>
  HttpResponse.json({ code: status, message: 'Access Denied', success: false }, { status })
const broken = (status = 500): Response =>
  HttpResponse.json({ code: status, message: '服务器内部错误', success: false }, { status })
const ok =
  (data: unknown): Answer =>
  () =>
    HttpResponse.json({ code: 200, message: 'Success', data, success: true })

function deferred(): { promise: Promise<void>; release: () => void } {
  let open: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    open = resolve
  })
  return { promise, release: () => open?.() }
}

function pick(answers: readonly Answer[], count: number): Answer {
  const chosen = answers[Math.min(count - 1, answers.length - 1)]
  if (chosen === undefined) throw new TypeError('No answer.')
  return chosen
}

const NOW = Date.now()

/** A small lineage: a source, a job running behind, a table, and the push service gone stale. */
const NODES = [
  { name: 'Binance', category: 'source', layer: 0, kind: 'source', status: 'RUNNING', lastSeenTime: NOW },
  {
    name: 'dws_kline_1m',
    category: 'dws',
    layer: 3,
    kind: 'table',
    status: 'DEGRADED',
    reason: 'checkpoint 延迟',
    lastSeenTime: NOW - 120_000,
    lagSeconds: 95,
  },
  { name: 'WebSocket Push', category: 'api', layer: 5, kind: 'api', status: 'STALE', lastSeenTime: NOW - 600_000 },
]
const LINKS = [
  { source: 'Binance', target: 'dws_kline_1m', protocol: 'Kafka', status: 'RUNNING' },
  { source: 'dws_kline_1m', target: 'WebSocket Push', protocol: 'WebSocket', status: 'DEGRADED' },
]
const SUMMARY = { nodeCount: 3, runningCount: 1, riskCount: 2, statusCounts: { RUNNING: 1, DEGRADED: 1, STALE: 1 } }

interface Options {
  nodes?: Answer[]
  links?: Answer[]
  summary?: Answer[]
}

function serveLineage(options: Options = {}) {
  const calls = { nodes: 0, links: 0, summary: 0 }
  const answer = (name: keyof typeof calls, answers: readonly Answer[] | undefined, fallback: Answer) => () => {
    calls[name] += 1
    return (answers === undefined ? fallback : pick(answers, calls[name]))()
  }
  server.use(
    http.post('/api/auth/refresh', () => respondWith('auth/refresh.ok')),
    http.get('/api/lineage/nodes', answer('nodes', options.nodes, ok(NODES))),
    http.get('/api/lineage/links', answer('links', options.links, ok(LINKS))),
    http.get('/api/lineage/summary', answer('summary', options.summary, ok(SUMMARY))),
  )
  return calls
}

async function renderLineage(path = '/data-lineage') {
  const rendered = await renderRoute({ history: [path] })
  await screen.findByRole('heading', { name: '数据血缘', level: 1 })
  return rendered
}

const drawing = (): Promise<HTMLElement> => screen.findByRole('figure', { name: '数据血缘拓扑图' })
const nodeButton = async (name: string): Promise<HTMLElement> =>
  within(await drawing()).getByRole('button', { name: new RegExp(`^${name}`) })
const detail = (): HTMLElement => screen.getByRole('complementary', { name: '节点详情' })
const queryDetail = (): HTMLElement | null => screen.queryByRole('complementary', { name: '节点详情' })

describe('lineage page · reading', () => {
  it('leads with the backend’s counts and the nodes at risk, then the lanes [E-L7-21→M77] [E-L7-22] [E-L7-23→M77]', async () => {
    const calls = serveLineage()
    await renderLineage()
    const figure = await drawing()
    expect(queryDetail()).not.toBeInTheDocument()
    expect(figure.querySelectorAll('foreignObject')).toHaveLength(3)
    expect(figure.querySelectorAll('path[marker-end]')).toHaveLength(2)
    expect(within(figure).getByText('数据源')).toBeInTheDocument()
    expect(within(figure).getByText('服务接口')).toBeInTheDocument()
    const counts = screen.getByRole('list', { name: '各状态节点数' })
    expect(counts).toHaveTextContent('运行中 1')
    expect(counts).toHaveTextContent('退化 1')
    const risk = screen.getByRole('region', { name: /风险节点/ })
    const entries = within(risk)
      .getAllByRole('button')
      .map((button) => button.textContent)
    expect(entries).toEqual([
      expect.stringMatching(/^数据滞后WebSocket Push最近活动 10 分钟前/),
      expect.stringMatching(/^退化dws_kline_1m最近活动 2 分钟前/),
    ])
    expect(calls).toMatchObject({ nodes: 1, links: 1, summary: 1 })
    expect(document.querySelector('[data-state]')).toBeNull()
  })

  it('selects a node to show its details and whole chain; pressing it again clears [E-L7-05→M77] [E-L7-25→M77]', async () => {
    const user = userEvent.setup()
    serveLineage()
    const { router } = await renderLineage()
    await user.click(await nodeButton('dws_kline_1m'))
    expect(router.state.location.search).toEqual({ node: 'dws_kline_1m' })
    expect(await within(detail()).findByText('checkpoint 延迟')).toBeInTheDocument()
    expect(detail()).toHaveTextContent('上游 1 个节点，下游 1 个节点')
    expect(detail()).toHaveTextContent('滞后 2 分钟')
    expect(within(await drawing()).getByText('WebSocket')).toBeInTheDocument()
    await user.click(within(detail()).getByRole('button', { name: /^WebSocket Push/ }))
    expect(router.state.location.search).toEqual({ node: 'WebSocket Push' })
    await user.click(await nodeButton('WebSocket Push'))
    expect(router.state.location.search).toEqual({})
    expect(queryDetail()).not.toBeInTheDocument()
  })

  it('takes 0 as a node’s identity and selects it [E-L7-03] [E-L7-04]', async () => {
    const user = userEvent.setup()
    serveLineage({
      nodes: [
        ok([
          { id: 0, name: 'Zero', layer: 0, status: 'RUNNING' },
          { id: 1, name: 'One', layer: 1, status: 'RUNNING' },
        ]),
      ],
      links: [ok([{ source: 0, target: 'One' }])],
    })
    const { router } = await renderLineage()
    expect((await drawing()).querySelectorAll('path[marker-end]')).toHaveLength(1)
    await user.click(await nodeButton('Zero'))
    expect(router.state.location.search).toEqual({ node: '0' })
    expect(within(detail()).getByRole('heading', { name: 'Zero' })).toBeInTheDocument()
  })

  it('writes the backend’s text as text [E-L7-26]', async () => {
    serveLineage({
      nodes: [ok([{ name: '<img src=x onerror=alert(1)>', layer: 0, status: 'STALE' }])],
      links: [ok([])],
    })
    await renderLineage()
    expect(await nodeButton('<img')).toHaveTextContent('<img src=x onerror=alert(1)>')
    expect(document.querySelector('img')).toBeNull()
  })

  it('shows long names whole on hover and scales the drawing by its size, not CSS zoom [E-L7-06→M77] [E-L7-07→M77]', async () => {
    const user = userEvent.setup()
    const long = 'Cross Source Validator — Multi-Exchange Price Verification'
    serveLineage({ nodes: [ok([{ name: long, layer: 2, status: 'RUNNING' }])], links: [ok([])] })
    await renderLineage()
    const button = await nodeButton('Cross Source')
    expect(button).toHaveAttribute('title', long)
    const svg = (await drawing()).querySelector('svg')
    const width = Number(svg?.getAttribute('width'))
    await user.click(screen.getByRole('button', { name: '缩小' }))
    expect(Number(svg?.getAttribute('width'))).toBeCloseTo(width * 0.75)
    expect(screen.getByRole('status', { name: '缩放比例' })).toHaveTextContent('75%')
    expect(svg?.getAttribute('style') ?? '').not.toContain('zoom')
    await user.click(screen.getByRole('button', { name: '原始大小' }))
    expect(Number(svg?.getAttribute('width'))).toBe(width)
  })

  it('steps from a fitted scale to the next step, not past it', async () => {
    const user = userEvent.setup()
    serveLineage()
    await renderLineage()
    const figure = await drawing()
    const svg = figure.querySelector('svg')
    const full = Number(svg?.getAttribute('width'))
    // jsdom lays nothing out: give the frame a width that fits the drawing at 60%.
    Object.defineProperty(figure, 'clientWidth', { value: Math.ceil(full * 0.6) + 1, configurable: true })
    await user.click(screen.getByRole('button', { name: '适应宽度' }))
    expect(screen.getByRole('status', { name: '缩放比例' })).toHaveTextContent('60%')
    await user.click(screen.getByRole('button', { name: '放大' }))
    expect(screen.getByRole('status', { name: '缩放比例' })).toHaveTextContent('75%')
    await user.click(screen.getByRole('button', { name: '适应宽度' }))
    await user.click(screen.getByRole('button', { name: '缩小' }))
    expect(screen.getByRole('status', { name: '缩放比例' })).toHaveTextContent('50%')
  })

  it('fades what the filters leave out, keeping every node in place', async () => {
    const user = userEvent.setup()
    const { router } = await (async () => {
      serveLineage()
      return renderLineage()
    })()
    await drawing()
    await user.click(screen.getByRole('switch', { name: '只看风险节点' }))
    expect(router.state.location.search).toEqual({ risk: '1' })
    expect(await nodeButton('Binance')).toHaveClass('opacity-30')
    expect(await nodeButton('dws_kline_1m')).not.toHaveClass('opacity-30')
    await user.type(screen.getByRole('textbox', { name: '名称' }), 'push')
    expect(await nodeButton('dws_kline_1m')).toHaveClass('opacity-30')
    expect((await drawing()).querySelectorAll('foreignObject')).toHaveLength(3)
    await user.click(screen.getByRole('button', { name: '清除筛选' }))
    expect(router.state.location.search).toEqual({})
  })

  it('lists every node, folded at first; a node chosen there is selected, and cleared when chosen again [E-L7-24] [E-L7-05→M77]', async () => {
    const user = userEvent.setup()
    serveLineage()
    await renderLineage()
    await drawing()
    const summary = screen.getByText('节点清单（3）')
    expect(summary.closest('details')).not.toHaveAttribute('open')
    await user.click(summary)
    const list = screen.getByRole('list', { name: '节点清单' })
    expect(within(list).getAllByRole('button')).toHaveLength(3)
    await user.click(within(list).getByRole('button', { name: /^Binance/ }))
    expect(within(detail()).getByRole('heading', { name: 'Binance' })).toBeInTheDocument()
    // Pressed again in the list, it is no longer selected, as in the drawing.
    await user.click(within(list).getByRole('button', { name: /^Binance/ }))
    expect(queryDetail()).not.toBeInTheDocument()
  })

  it('refuses a lineage where a name matches two nodes, naming it, rather than joining links to either [E-L7-27→M77]', async () => {
    serveLineage({
      nodes: [
        ok([
          { name: 'dup', layer: 0 },
          { name: 'dup', layer: 1 },
        ]),
      ],
    })
    await renderLineage()
    expect(await screen.findByText('血缘数据有重名节点，无法确定链路端点')).toBeInTheDocument()
    expect(screen.getByText(/以下名称对应多个节点：dup/)).toBeInTheDocument()
    expect(screen.queryByRole('figure', { name: '数据血缘拓扑图' })).not.toBeInTheDocument()
  })
})

describe('lineage page · failures', () => {
  it('nodes failing is an error to retry; a retry reading none says there is nothing [E-L7-01] [E-L7-02→M77]', async () => {
    const user = userEvent.setup()
    serveLineage({ nodes: [() => broken(), ok([])] })
    await renderLineage()
    expect(await screen.findByText('血缘节点读取失败')).toBeInTheDocument()
    expect(screen.queryByRole('figure', { name: '数据血缘拓扑图' })).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重试' }))
    expect(await screen.findByText('当前没有可展示的数据血缘节点')).toBeInTheDocument()
    expect(screen.queryByText('血缘节点读取失败')).not.toBeInTheDocument()
  })

  it('links failing keeps the nodes without links, says so, and its retry restores them [E-L7-17→M77] [E-L7-18→M77] [E-L7-19]', async () => {
    const user = userEvent.setup()
    serveLineage({ links: [() => broken(), ok(LINKS)] })
    await renderLineage()
    expect(await screen.findByText(/当前仅展示节点运行状态，图中没有链路。/)).toBeInTheDocument()
    const figure = await drawing()
    expect(figure.querySelectorAll('foreignObject')).toHaveLength(3)
    expect(figure.querySelectorAll('path[marker-end]')).toHaveLength(0)
    await user.click(screen.getByRole('button', { name: '重试链路' }))
    await waitFor(() => {
      expect(figure.querySelectorAll('path[marker-end]')).toHaveLength(2)
    })
    expect(screen.queryByText('血缘链路暂不可用')).not.toBeInTheDocument()
  })

  it('a refresh that fails keeps the last nodes and says how old they are', async () => {
    const user = userEvent.setup()
    serveLineage({ nodes: [ok(NODES), () => broken()] })
    await renderLineage()
    await drawing()
    await user.click(screen.getByRole('button', { name: '刷新' }))
    expect(await screen.findByText('刷新失败')).toBeInTheDocument()
    expect(screen.getByText(/读到的节点状态，可能已经变化/)).toBeInTheDocument()
    expect((await drawing()).querySelectorAll('foreignObject')).toHaveLength(3)
  })

  it('marks the counts as old when their refresh failed', async () => {
    const user = userEvent.setup()
    serveLineage({ summary: [ok(SUMMARY), () => broken()] })
    await renderLineage()
    await drawing()
    expect(screen.queryByText(/汇总刷新失败/)).not.toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '刷新' }))
    expect(await screen.findByText(/汇总刷新失败，以上是 .*读到的计数/)).toBeInTheDocument()
    expect(screen.getByRole('list', { name: '各状态节点数' })).toHaveTextContent('运行中 1')
  })

  it('drops a selection whose node is gone after a refresh [E-L7-16]', async () => {
    const user = userEvent.setup()
    serveLineage({ nodes: [ok(NODES), ok(NODES.slice(0, 2))] })
    const { router } = await renderLineage('/data-lineage?node=WebSocket%20Push')
    await drawing()
    expect(await within(detail()).findByRole('heading', { name: 'WebSocket Push' })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '刷新' }))
    await waitFor(() => {
      expect(router.state.location.search).toEqual({})
    })
    expect(queryDetail()).not.toBeInTheDocument()
  })

  it('a page left while reading takes no late answer [E-L7-20]', async () => {
    const late = deferred()
    serveLineage({
      nodes: [
        async () => {
          await late.promise
          return ok(NODES)()
        },
      ],
    })
    const { router } = await renderRoute({ history: ['/data-lineage'] })
    await screen.findByRole('heading', { name: '数据血缘', level: 1 })
    await act(async () => {
      router.history.push('/somewhere-else')
      await router.load()
    })
    await act(async () => {
      late.release()
      await late.promise
    })
    expect(screen.queryByRole('heading', { name: '数据血缘', level: 1 })).not.toBeInTheDocument()
  })
})

describe('lineage page · refusal', () => {
  it('any read refused hides everything; only a refresh reading all three lifts it [E-L7-08] [E-L7-09] [E-L7-13]', async () => {
    const user = userEvent.setup()
    serveLineage({
      nodes: [() => refused(), ok(NODES), ok(NODES)],
      links: [ok(LINKS), () => broken(), ok(LINKS)],
    })
    const { router } = await renderLineage('/data-lineage?node=Binance')
    expect(await screen.findByText('当前账号无权查看数据血缘')).toBeInTheDocument()
    expect(screen.queryByRole('figure', { name: '数据血缘拓扑图' })).not.toBeInTheDocument()
    expect(screen.queryByRole('region', { name: /风险节点/ })).not.toBeInTheDocument()
    await waitFor(() => {
      expect(router.state.location.search).toEqual({})
    })
    // Nodes now read, links fail: not enough to lift it.
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    await waitFor(() => {
      expect(screen.getByRole('button', { name: '重新检查权限' })).toBeEnabled()
    })
    expect(screen.getByText('当前账号无权查看数据血缘')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: '重新检查权限' }))
    expect(await drawing()).toBeInTheDocument()
    expect(screen.getByText('节点清单（3）').closest('details')).not.toHaveAttribute('open')
  })

  it('an older read answering after a refusal does not bring the page back [E-L7-14] [E-L7-15]', async () => {
    const user = userEvent.setup()
    const late = deferred()
    serveLineage({
      nodes: [
        ok(NODES),
        async () => {
          await late.promise
          return ok(NODES)()
        },
      ],
      links: [ok(LINKS), () => refused()],
    })
    await renderLineage()
    await drawing()
    await user.click(screen.getByRole('button', { name: '刷新' }))
    expect(await screen.findByText('当前账号无权查看数据血缘')).toBeInTheDocument()
    await act(async () => {
      late.release()
      await late.promise
    })
    expect(screen.getByText('当前账号无权查看数据血缘')).toBeInTheDocument()
    expect(screen.queryByRole('figure', { name: '数据血缘拓扑图' })).not.toBeInTheDocument()
  })

  it('is open to every signed-in account [E-L7-38]', async () => {
    serveLineage()
    await renderLineage()
    expect(screen.getByRole('link', { name: '数据血缘' })).toBeInTheDocument()
  })
})
