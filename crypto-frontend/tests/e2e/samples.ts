import type { Page, Route } from '@playwright/test'

import { isTotalRead, totalPageBody } from '../support/fixtures/alert-totals.ts'
import { sample, type SampleName } from '../support/fixtures/samples.ts'

/** Answers an intercepted request with a shared sample: `page.route('**\/api/auth/login', (r) => fulfillWith(r, 'auth/login.ok'))`. */
export async function fulfillWith(route: Route, name: SampleName): Promise<void> {
  const { status, headers, body } = sample(name)
  await route.fulfill({ status, contentType: 'application/json', headers: { ...headers }, body: JSON.stringify(body) })
}

/**
 * Answers what every workspace page asks for besides its own data: the pulse strip's fused prices,
 * unread count and the monitoring reads its status summary comes from (the pipeline runs, the sources
 * are short for some symbols). The realtime link is refused (there is no backend), so the strip shows its polling
 * state; a test that needs a live link routes the WebSocket itself before calling this.
 */
export async function serveWorkspaceShell(target: Pick<Page, 'route' | 'routeWebSocket'>): Promise<void> {
  await target.routeWebSocket('**/ws/websocket', (socket) => {
    void socket.close()
  })
  await target.route('**/api/market/price?*', (route) =>
    fulfillWith(
      route,
      new URL(route.request().url()).searchParams.get('symbol') === 'ETH-USDT'
        ? 'market/price.eth'
        : 'market/price.btc',
    ),
  )
  await target.route('**/api/alerts/unread/count', (route) => fulfillWith(route, 'alerts/unread-count.ok'))
  await target.route('**/api/monitor/overview', (route) => fulfillWith(route, 'monitor/overview.ok'))
  await target.route('**/api/monitor/sources', (route) => fulfillWith(route, 'monitor/sources.degraded'))
}

/**
 * Answers the public market data the sign-in scene reads: BTC and ETH have prices and BTC has candles;
 * the other symbols are unknown to the backend.
 */
export async function serveMarketBackdrop(target: Pick<Page, 'route'>): Promise<void> {
  await target.route('**/api/market/list', (route) => fulfillWith(route, 'market/list.ok'))
  await target.route('**/api/market/price?*', (route) => {
    const symbol = new URL(route.request().url()).searchParams.get('symbol')
    const name =
      symbol === 'BTC-USDT' ? 'market/price.btc' : symbol === 'ETH-USDT' ? 'market/price.eth' : 'market/price.not-found'
    return fulfillWith(route, name)
  })
  await target.route('**/api/market/kline?*', (route) =>
    fulfillWith(
      route,
      new URL(route.request().url()).searchParams.get('symbol') === 'BTC-USDT'
        ? 'market/kline.btc'
        : 'market/kline.empty',
    ),
  )
}

/** Answers the dashboard's monitoring and alert reads with the shared samples, with `overrides` first. */
export async function serveDashboard(
  target: Pick<Page, 'route'>,
  overrides: Partial<Record<string, SampleName>> = {},
): Promise<void> {
  const answers: Record<string, SampleName> = {
    '**/api/monitor/overview': 'monitor/overview.ok',
    '**/api/monitor/latency': 'monitor/latency.ok',
    '**/api/monitor/sources': 'monitor/sources.degraded',
    '**/api/monitor/dq': 'monitor/dq.ok',
    '**/api/monitor/dq/incident': 'monitor/incident.watch',
    '**/api/monitor/dq/remediation': 'monitor/remediation.none',
    '**/api/monitor/dq/trend?*': 'monitor/dq-trend.ok',
    '**/api/monitor/sources/trend?*': 'monitor/sources-trend.ok',
    '**/api/market/kline?*': 'market/kline.btc',
    '**/api/market/list': 'market/list.ok',
    ...overrides,
  }
  await Promise.all(
    Object.entries(answers).map(([url, name]) => target.route(url, (route) => fulfillWith(route, name))),
  )
  // The latest alerts, and the whole-store totals the backlog is counted from (one-row reads).
  await target.route('**/api/alerts?*', (route) => {
    const search = new URL(route.request().url()).searchParams
    return isTotalRead(search)
      ? route.fulfill({ json: totalPageBody(search) })
      : fulfillWith(route, overrides['**/api/alerts?*'] ?? 'alerts/latest.ok')
  })
}

/**
 * Answers the market page's own reads: the list, the watchlist, the candles of any pair (live or around
 * a moment), the model's signals, the pivot levels and the funding facts.
 */
export async function serveMarket(target: Pick<Page, 'route'>): Promise<{ lists: number; saves: unknown[] }> {
  const calls = { lists: 0, saves: [] as unknown[] }
  await target.route('**/api/market/list', async (route) => {
    calls.lists += 1
    await fulfillWith(route, 'market/list.ok')
  })
  await target.route('**/api/user/symbols', async (route) => {
    if (route.request().method() !== 'PUT') {
      await fulfillWith(route, 'user/symbols.ok')
      return
    }
    const body: unknown = route.request().postDataJSON()
    calls.saves.push(body)
    const symbols = typeof body === 'object' && body !== null && 'symbols' in body ? body.symbols : []
    await route.fulfill({ json: { code: 200, message: 'Success', data: { selectedSymbols: symbols } } })
  })
  await target.route('**/api/user/preferences/symbols/quote-currencies', (route) =>
    fulfillWith(route, 'user/quote-currencies.ok'),
  )
  await target.route('**/api/market/kline?*', (route) => fulfillWith(route, 'market/kline.btc'))
  await target.route('**/api/market/kline/*', (route) => fulfillWith(route, 'market/kline.btc'))
  await target.route('**/api/analysis/model/signals?*', (route) => fulfillWith(route, 'analysis/signals.1m'))
  await target.route('**/api/analysis/levels/*', (route) => fulfillWith(route, 'analysis/levels.ok'))
  await target.route('**/api/market/funding-rates/*', (route) => fulfillWith(route, 'market/funding.observed'))
  return calls
}

/**
 * Answers the alerts workspace: the captured page of open alerts (whatever the conditions), the
 * whole-store totals, one alert in full (the one with a brief for record 15), the routing overview and
 * the rules. Counts the reads of the list.
 */
export async function serveAlerts(target: Pick<Page, 'route'>): Promise<{ lists: string[]; events: unknown[] }> {
  const calls = { lists: [] as string[], events: [] as unknown[] }
  await target.route('**/api/user/symbols', (route) => fulfillWith(route, 'user/symbols.ok'))
  await target.route('**/api/alerts?*', async (route) => {
    const search = new URL(route.request().url()).searchParams
    if (isTotalRead(search)) {
      await route.fulfill({ json: totalPageBody(search) })
      return
    }
    calls.lists.push(search.toString())
    await fulfillWith(route, 'alerts/page.open')
  })
  await target.route(/\/api\/alerts\/\d+$/, (route) =>
    fulfillWith(route, route.request().url().endsWith('/15') ? 'alerts/detail.with-brief' : 'alerts/detail.whale'),
  )
  await target.route('**/api/alerts/notifications/overview?*', (route) =>
    fulfillWith(route, 'alerts/notifications.overview'),
  )
  await target.route('**/api/alerts/notifications/rules', (route) =>
    fulfillWith(route, 'alerts/notifications.rules.empty'),
  )
  await target.route('**/api/cognition/why/*', (route) =>
    fulfillWith(route, route.request().url().endsWith('/15') ? 'cognition/why.sidecar' : 'cognition/why.fallback'),
  )
  await target.route('**/api/cognition/kpi/event', async (route) => {
    calls.events.push(route.request().postDataJSON())
    await route.fulfill({ json: { code: 200, message: 'Success', data: null } })
  })
  await target.route('**/api/cognition/feedback', (route) =>
    route.fulfill({ json: { code: 200, message: 'Success', data: null } }),
  )
  return calls
}

/** Answers the arbitrage page with `name` for every read of the opportunities; records each read's parameters. */
export async function serveArbitrage(
  target: Pick<Page, 'route'>,
  name: SampleName = 'arbitrage/opportunities.ok',
): Promise<{ reads: URLSearchParams[] }> {
  const calls = { reads: [] as URLSearchParams[] }
  await target.route('**/api/arbitrage/opportunities?*', async (route) => {
    calls.reads.push(new URL(route.request().url()).searchParams)
    await fulfillWith(route, name)
  })
  return calls
}

/**
 * Answers the strategies page: the captured list, a passing check, and the captured answers of a
 * create, a switch and a delete; records each write's method, path and query.
 */
export async function serveStrategies(target: Pick<Page, 'route'>): Promise<{ writes: string[] }> {
  const calls = { writes: [] as string[] }
  await target.route('**/api/user/symbols', (route) => fulfillWith(route, 'user/symbols.ok'))
  await target.route(/\/api\/strategies(\/.*)?(\?.*)?$/, async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    if (request.method() === 'GET') {
      await fulfillWith(route, 'strategies/list.ok')
      return
    }
    calls.writes.push(`${request.method()} ${url.pathname}${url.search}`)
    if (url.pathname.endsWith('/validate')) await fulfillWith(route, 'strategies/validate.ok')
    else if (url.pathname.endsWith('/toggle')) await fulfillWith(route, 'strategies/toggled')
    else if (request.method() === 'DELETE') await fulfillWith(route, 'strategies/deleted')
    else await fulfillWith(route, 'strategies/created')
  })
  return calls
}

/**
 * Answers the backtest page: the captured catalogue, a submitted job that made the run of the captured
 * result, and the captured recent runs; records each submitted body.
 */
export async function serveBacktest(target: Pick<Page, 'route'>, dataVersion?: string): Promise<{ runs: unknown[] }> {
  const calls = { runs: [] as unknown[] }
  await target.route('**/api/user/symbols', (route) => fulfillWith(route, 'user/symbols.ok'))
  await target.route('**/api/backtests/strategies', (route) => fulfillWith(route, 'backtests/strategies.ok'))
  await target.route('**/api/backtests/jobs', async (route) => {
    calls.runs.push(route.request().postDataJSON())
    await fulfillWith(route, 'backtests/job.queued')
  })
  // The job, done: under the captured job's id, pointing at the run the captured result answers for.
  await target.route('**/api/backtests/jobs/*', async (route) => {
    const { body } = sample('backtests/job.succeeded')
    const data = typeof body === 'object' && body !== null && 'data' in body ? body.data : undefined
    await route.fulfill({
      json: {
        code: 200,
        message: 'Success',
        data:
          typeof data === 'object' && data !== null
            ? {
                ...data,
                runId: 'ec38359978774842b42aed75f317fb72',
                ...(dataVersion === undefined ? {} : { dataVersion }),
              }
            : data,
      },
    })
  })
  await target.route('**/api/backtests/runs/*', (route) => fulfillWith(route, 'backtests/result.ok'))
  await target.route('**/api/analysis/backtest/runs/recent?*', (route) => fulfillWith(route, 'backtests/recent.ok'))
  await serveRunTags(target, dataVersion)
  return calls
}

/** The captured run tags, answered for the run asked about: the capture is of another run id. */
async function serveRunTags(target: Pick<Page, 'route'>, dataVersion?: string): Promise<void> {
  await target.route('**/api/backtests/runs/*/tags', async (route) => {
    const runId = new URL(route.request().url()).pathname.split('/').at(-2)
    const { body } = sample('backtests/run-tags')
    const data = typeof body === 'object' && body !== null && 'data' in body ? body.data : undefined
    const tags = typeof data === 'object' && data !== null && 'tags' in data ? data.tags : undefined
    await route.fulfill({
      json: {
        code: 200,
        message: 'Success',
        data:
          typeof data === 'object' && data !== null
            ? {
                ...data,
                runId,
                ...(dataVersion === undefined || typeof tags !== 'object' || tags === null
                  ? {}
                  : { tags: { ...tags, data_version: dataVersion } }),
              }
            : data,
      },
    })
  })
}

/**
 * Answers the paper trading page: the account made from the captured backtest (for any account id),
 * a live feed that moved it on, and the account the backtest hand-off makes; records the hand-off bodies.
 */
export async function servePaper(
  target: Pick<Page, 'route'>,
  dataVersion?: string,
): Promise<{ handOffs: (string | null)[] }> {
  const calls = { handOffs: [] as (string | null)[] }
  async function reply(route: Route, name: 'paper/from-backtest' | 'paper/fed.realtime', accountId?: string) {
    const { body } = sample(name)
    const data = typeof body === 'object' && body !== null && 'data' in body ? body.data : undefined
    await route.fulfill({
      json: {
        code: 200,
        message: 'Success',
        data:
          typeof data === 'object' && data !== null
            ? {
                ...data,
                ...(accountId === undefined ? {} : { accountId }),
                ...(dataVersion === undefined ? {} : { sourceDataVersion: dataVersion }),
              }
            : data,
      },
    })
  }
  await target.route('**/api/user/symbols', (route) => fulfillWith(route, 'user/symbols.ok'))
  // A live feed of the account asked for: the captured answer, under that account's id.
  await target.route('**/api/paper-trading/accounts/*/feed/realtime', async (route) => {
    const accountId = new URL(route.request().url()).pathname.split('/').at(-3)
    await reply(route, 'paper/fed.realtime', accountId)
  })
  await target.route('**/api/paper-trading/accounts/*', (route) => reply(route, 'paper/from-backtest'))
  await target.route('**/api/paper-trading/accounts?*', (route) => fulfillWith(route, 'paper/accounts'))
  await target.route('**/api/backtests/runs/*/paper-trading-account', async (route) => {
    calls.handOffs.push(route.request().postData())
    await reply(route, 'paper/from-backtest')
  })
  await target.route('**/api/cognition/kpi/event', (route) =>
    route.fulfill({ json: { code: 200, message: 'Success', data: null } }),
  )
  await serveRunTags(target, dataVersion)
  return calls
}
