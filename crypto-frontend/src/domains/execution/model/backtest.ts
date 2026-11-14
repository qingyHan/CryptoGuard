/**
 * Backtests: the strategies the engine runs, their parameters, a run's settings and the recent runs.
 * Strategy and money settings are checked against the execution contract before a run is sent;
 * invalid parameters are refused, not replaced with defaults. The window is at most 31 days,
 * fees at most 10%, and integer slippage must leave a positive sell price.
 */
import { normalizeSymbol } from '@/domains/market/model'
import { isRecord, momentIn, numberIn, textIn } from '@/shared/lib/fields'
import { MAX_SLIPPAGE_BPS } from './execution-costs'

interface StrategyParameter {
  key: string
  label: string
  min: number
  max: number
  step: number
  /** Decimals accepted. */
  digits: number
  defaultValue: number
}

export interface BacktestStrategy {
  id: 'MACD' | 'RSI' | 'BOLLINGER' | 'KDJ'
  label: string
  parameters: readonly StrategyParameter[]
}

const whole = (key: string, label: string, min: number, max: number, defaultValue: number): StrategyParameter => ({
  key,
  label,
  min,
  max,
  step: 1,
  digits: 0,
  defaultValue,
})

const threshold = (key: string, label: string, defaultValue: number): StrategyParameter => ({
  key,
  label,
  min: 0,
  max: 100,
  step: 1,
  digits: 1,
  defaultValue,
})

/** The engine's strategies (`service/strategy`), with the keys and ranges it reads. */
export const BACKTEST_STRATEGIES: readonly BacktestStrategy[] = [
  {
    id: 'MACD',
    label: 'MACD 金叉死叉',
    parameters: [
      whole('fastPeriod', '快线周期', 2, 100, 12),
      whole('slowPeriod', '慢线周期', 3, 200, 26),
      whole('signalPeriod', '信号线周期', 1, 100, 9),
    ],
  },
  {
    id: 'RSI',
    label: 'RSI 超买超卖',
    parameters: [
      whole('rsiPeriod', 'RSI 周期', 2, 100, 14),
      threshold('oversoldThreshold', '超卖线', 30),
      threshold('overboughtThreshold', '超买线', 70),
    ],
  },
  {
    id: 'BOLLINGER',
    label: '布林带突破',
    parameters: [
      whole('bollingerPeriod', '周期', 2, 200, 20),
      { key: 'stdDevMultiplier', label: '标准差倍数', min: 0.1, max: 10, step: 0.1, digits: 2, defaultValue: 2 },
    ],
  },
  {
    id: 'KDJ',
    label: 'KDJ',
    parameters: [
      whole('kdjPeriod', '周期', 2, 200, 9),
      threshold('oversoldThreshold', '超卖线', 20),
      threshold('overboughtThreshold', '超买线', 80),
    ],
  },
]

export const strategyOf = (id: string): BacktestStrategy | undefined =>
  BACKTEST_STRATEGIES.find((each) => each.id === id.toUpperCase())

export interface CatalogueEntry {
  id: string
  name: string
  description: string | undefined
}

/**
 * `GET /backtests/strategies`: a list of names or of `{id|code|name, name, description}`. Anything
 * else — not a list, an empty name, an entry without one — breaks the catalogue. An empty list says
 * nothing about which strategies run; the page keeps its own then.
 */
export function catalogueFrom(data: unknown): CatalogueEntry[] {
  if (!Array.isArray(data)) throw new TypeError('策略目录响应格式无效')
  return data.map((item: unknown) => {
    if (typeof item === 'string' && item.trim() !== '')
      return { id: item.trim().toUpperCase(), name: item.trim(), description: undefined }
    if (isRecord(item)) {
      const id = textIn(item, 'id', 'code', 'name')
      if (id !== undefined)
        return { id: id.toUpperCase(), name: textIn(item, 'name') ?? id, description: textIn(item, 'description') }
    }
    throw new TypeError('策略目录响应格式无效')
  })
}

/** Where the bars come from and how the engine steps through them. */
export type DataMode = 'kline' | 'trade-bars' | 'trade-ticks'

export const DATA_MODES: readonly { mode: DataMode; label: string }[] = [
  { mode: 'kline', label: 'K 线（按周期）' },
  { mode: 'trade-bars', label: '成交明细聚合为 K 线' },
  { mode: 'trade-ticks', label: '成交明细逐笔（TICK）' },
]

export const INTERVALS = ['1m', '5m', '15m', '1h'] as const

/** The longest window the backend runs. */
const MAX_SPAN_MS = 31 * 86_400_000

export interface BacktestDraft {
  strategy: BacktestStrategy['id']
  symbol: string
  /** Epoch ms. */
  start: number
  end: number
  mode: DataMode
  interval: (typeof INTERVALS)[number]
  initialCash: string
  /** Percent of each fill's value. */
  feePct: string
  slippageBps: string
  /** Percent of the cash a buy may use. */
  positionPct: string
  /** By strategy, by key, as typed: switching strategies keeps what was typed for each. */
  parameters: Readonly<Record<string, Readonly<Record<string, string>>>>
}

const defaultsOf = (strategy: BacktestStrategy): Record<string, string> =>
  Object.fromEntries(strategy.parameters.map((each) => [each.key, String(each.defaultValue)]))

/** A new run: MACD on BTC-USDT over the last day of 1-minute bars, the baseline's money settings. */
export function newBacktestDraft(now: number): BacktestDraft {
  return {
    strategy: 'MACD',
    symbol: 'BTC-USDT',
    start: now - 86_400_000,
    end: now,
    mode: 'kline',
    interval: '1m',
    initialCash: '10000',
    feePct: '0.1',
    slippageBps: '5',
    positionPct: '95',
    parameters: Object.fromEntries(BACKTEST_STRATEGIES.map((each) => [each.id, defaultsOf(each)])),
  }
}

export type BacktestField = 'window' | 'initialCash' | 'feePct' | 'slippageBps' | 'positionPct' | `parameter:${string}`

function numberProblem(text: string, label: string, min: number, max: number, digits: number): string | undefined {
  const value = Number(text)
  if (text.trim() === '' || !Number.isFinite(value) || value < min || value > max) {
    return `${label}须在 ${String(min)}–${String(max)} 之间`
  }
  const scaled = value * 10 ** digits
  if (Math.abs(scaled - Math.round(scaled)) > 1e-9) {
    return digits === 0 ? `${label}须为整数` : `${label}最多 ${String(digits)} 位小数`
  }
  return undefined
}

/** What is wrong with the draft, by field; empty when it can be run. */
export function backtestProblems(draft: BacktestDraft): Partial<Record<BacktestField, string>> {
  const problems: Partial<Record<BacktestField, string>> = {}
  if (!(draft.start < draft.end)) problems.window = '开始时间必须早于结束时间'
  else if (draft.end - draft.start > MAX_SPAN_MS) problems.window = '回测区间最长 31 天'
  const cash = Number(draft.initialCash)
  if (draft.initialCash.trim() === '' || !Number.isFinite(cash) || cash <= 0) problems.initialCash = '初始资金须大于 0'
  const fee = numberProblem(draft.feePct, '手续费率（%）', 0, 10, 4)
  if (fee !== undefined) problems.feePct = fee
  const slippage = numberProblem(draft.slippageBps, '滑点（bps）', 0, MAX_SLIPPAGE_BPS, 0)
  if (slippage !== undefined) problems.slippageBps = slippage
  const position = Number(draft.positionPct)
  if (draft.positionPct.trim() === '' || !Number.isFinite(position) || position <= 0 || position > 100) {
    problems.positionPct = '仓位比例须大于 0%、不超过 100%'
  }
  const strategy = strategyOf(draft.strategy)
  const typed = draft.parameters[draft.strategy] ?? {}
  for (const parameter of strategy?.parameters ?? []) {
    const problem = numberProblem(
      typed[parameter.key] ?? '',
      parameter.label,
      parameter.min,
      parameter.max,
      parameter.digits,
    )
    if (problem !== undefined) problems[`parameter:${parameter.key}`] = problem
  }
  const value = (key: string): number => Number(typed[key])
  if (
    draft.strategy === 'MACD' &&
    problems['parameter:slowPeriod'] === undefined &&
    value('slowPeriod') <= value('fastPeriod')
  ) {
    problems['parameter:slowPeriod'] = '慢线周期须大于快线周期'
  }
  if (
    (draft.strategy === 'RSI' || draft.strategy === 'KDJ') &&
    problems['parameter:overboughtThreshold'] === undefined &&
    value('overboughtThreshold') <= value('oversoldThreshold')
  ) {
    problems['parameter:overboughtThreshold'] = '超买线须高于超卖线'
  }
  return problems
}

/** The body of `POST /backtests/jobs` (`BacktestParams`): times in epoch ms, shares as fractions. */
export function backtestBody(draft: BacktestDraft): Readonly<Record<string, unknown>> {
  const strategy = strategyOf(draft.strategy)
  const typed = draft.parameters[draft.strategy] ?? {}
  return {
    strategyType: draft.strategy,
    symbol: draft.symbol,
    startTime: draft.start,
    endTime: draft.end,
    interval: draft.interval,
    dataSource: draft.mode === 'kline' ? 'KLINE' : 'TRADE',
    engineMode: draft.mode === 'trade-ticks' ? 'TICK' : 'BAR',
    initialCash: Number(draft.initialCash),
    feeRate: Number(draft.feePct) / 100,
    slippageBps: Number(draft.slippageBps),
    positionSize: Number(draft.positionPct) / 100,
    strategyParams: Object.fromEntries((strategy?.parameters ?? []).map((each) => [each.key, Number(typed[each.key])])),
  }
}

const RUN_ID = /^[a-f0-9]{32}$/

const isRunId = (text: string | undefined): text is string => text !== undefined && RUN_ID.test(text)

type BacktestJobStatus = 'queued' | 'running' | 'succeeded' | 'failed' | 'cancelled'

/** How far a running job has got; the backend reports the step, never a percentage. */
export type BacktestJobPhase = 'queued' | 'loading-data' | 'running-strategy' | 'persisting' | 'done'

const JOB_STATUSES: Readonly<Record<string, BacktestJobStatus>> = {
  QUEUED: 'queued',
  RUNNING: 'running',
  SUCCEEDED: 'succeeded',
  FAILED: 'failed',
  CANCELLED: 'cancelled',
}

const JOB_PHASES: Readonly<Record<string, BacktestJobPhase>> = {
  QUEUED: 'queued',
  LOADING_DATA: 'loading-data',
  RUNNING_STRATEGY: 'running-strategy',
  PERSISTING: 'persisting',
  DONE: 'done',
}

/** A backtest the backend runs on its own: submitted, then read until it ends. */
export interface BacktestJob {
  jobId: string
  status: BacktestJobStatus
  phase: BacktestJobPhase | undefined
  /** A cancel was asked for; a running job stops at its next check, or finishes if it was already saving. */
  cancelRequested: boolean
  /** The run it made, once it succeeded (32 hex digits). */
  runId: string | undefined
  dataSource: string | undefined
  engineMode: string | undefined
  dataVersion: string | undefined
  errorCode: number | undefined
  /** The backend's reason for a rule it enforced; a generic line for an internal error. */
  errorMessage: string | undefined
  submittedAt: number | undefined
  startedAt: number | undefined
  finishedAt: number | undefined
}

export const jobActive = (job: BacktestJob | undefined): boolean =>
  job?.status === 'queued' || job?.status === 'running'

/** A job as the backend answers it; one without an id or a known status is not one. */
export function backtestJobOf(data: unknown): BacktestJob {
  const jobId = isRecord(data) ? textIn(data, 'jobId') : undefined
  const status = isRecord(data) ? JOB_STATUSES[textIn(data, 'status') ?? ''] : undefined
  if (!isRecord(data) || !isRunId(jobId) || status === undefined) throw new TypeError('回测任务响应格式无效')
  const runId = textIn(data, 'runId')
  if (status === 'succeeded' && !isRunId(runId)) throw new TypeError('回测任务响应格式无效')
  const code = numberIn(data, 'errorCode')
  return {
    jobId,
    status,
    phase: JOB_PHASES[textIn(data, 'phase') ?? ''],
    cancelRequested: data['cancelRequested'] === true,
    runId: isRunId(runId) ? runId : undefined,
    dataSource: textIn(data, 'dataSource'),
    engineMode: textIn(data, 'engineMode'),
    dataVersion: textIn(data, 'dataVersion'),
    errorCode: code !== undefined && Number.isSafeInteger(code) ? code : undefined,
    errorMessage: textIn(data, 'errorMessage'),
    submittedAt: momentIn(data, 'createdAt'),
    startedAt: momentIn(data, 'startedAt'),
    finishedAt: momentIn(data, 'finishedAt'),
  }
}

export interface RecentRun {
  runId: string
  strategy: string | undefined
  symbol: string | undefined
  interval: string | undefined
  startAt: number | undefined
  endAt: number | undefined
  initialCash: number | undefined
  finalCash: number | undefined
  totalReturnPct: number | undefined
  maxDrawdownPct: number | undefined
  sharpe: number | undefined
  /** The run finished: stored as SUCCESS, answered at once as COMPLETED. */
  completed: boolean
  status: string | undefined
  createdAt: number | undefined
}

/** `GET /analysis/backtest/runs/recent`: a list of objects, newest first; anything else is broken. */
export function recentRunsFrom(data: unknown): RecentRun[] {
  if (!Array.isArray(data) || !data.every(isRecord)) throw new TypeError('回测历史响应格式无效')
  return data.flatMap((row) => {
    const runId = textIn(row, 'runId')
    if (runId === undefined) return []
    const status = textIn(row, 'status')?.toUpperCase()
    const symbol = textIn(row, 'symbol')
    return [
      {
        runId,
        strategy: textIn(row, 'strategyType'),
        symbol: symbol === undefined ? undefined : (normalizeSymbol(symbol) ?? symbol),
        interval: textIn(row, 'interval'),
        startAt: momentIn(row, 'startTime'),
        endAt: momentIn(row, 'endTime'),
        initialCash: numberIn(row, 'initialCash'),
        finalCash: numberIn(row, 'finalCash'),
        totalReturnPct: numberIn(row, 'totalReturn'),
        maxDrawdownPct: numberIn(row, 'maxDrawdown'),
        sharpe: numberIn(row, 'sharpeRatio'),
        completed: status === 'SUCCESS' || status === 'COMPLETED',
        status,
        createdAt: momentIn(row, 'createdAt'),
      },
    ]
  })
}

/** The difference `a − b` signed with two decimals; unknown when either side is. */
export function diffText(a: number | undefined, b: number | undefined): string {
  if (a === undefined || b === undefined) return '—'
  const diff = a - b
  const text = Math.abs(diff).toFixed(2)
  return diff > 0 && text !== '0.00' ? `+${text}` : diff < 0 && text !== '0.00' ? `−${text}` : text
}

/** What the address says: the run opened and the runs compared (2–4). */
export interface BacktestSearch {
  run?: string | undefined
  compare?: string | undefined
}

export const MAX_COMPARED = 4

export function backtestAddressOf(search: BacktestSearch): { run: string | undefined; compare: string[] } {
  const compare = [...new Set((search.compare ?? '').split(',').filter((id) => isRunId(id)))].slice(0, MAX_COMPARED)
  return { run: isRunId(search.run) ? search.run : undefined, compare }
}
