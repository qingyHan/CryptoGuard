/**
 * Paper trading: an account the trading engine moves bar by bar on live prices (or bars written by
 * hand to debug), never sending an order. On a live bar the backend computes the account's strategy
 * signal on the recent bars, with the same implementation as a backtest; a manual account holds unless
 * an explicit current human signal is supplied. Recovery does not invent offline human instructions.
 * A feed's answer says whether the bar
 * was taken: one at the same moment as the newest is a duplicate, an earlier one is stale. The backend lists the reader's accounts; a stopped account is read-only (a feed is
 * refused with 409) and a deleted one is gone from every read.
 */
import { isRecord, momentIn, numberIn, recordAt, textIn } from '@/shared/lib/fields'

import { resultFrom, type RunResult } from './result'
import { paperFeedProgressFrom, type PaperFeedProgress } from './paper-feed'
import { MAX_SLIPPAGE_BPS } from './execution-costs'

interface PaperSource {
  runId: string
  dataVersion: string | undefined
  codeVersion: string | undefined
}

/** Running takes bars; stopped is read-only. A deleted account is never answered. */
type PaperStatus = 'running' | 'stopped'

const STATUSES: Readonly<Record<string, PaperStatus>> = { RUNNING: 'running', STOPPED: 'stopped' }

const statusIn = (fields: Readonly<Record<string, unknown>>): PaperStatus | undefined => {
  const text = textIn(fields, 'status')
  return text === undefined ? undefined : STATUSES[text]
}

export interface PaperSnapshot {
  accountId: string
  symbol: string | undefined
  strategyType: string | undefined
  status: PaperStatus | undefined
  /** Never sends an order (always true). */
  advisoryOnly: boolean | undefined
  initialCash: number | undefined
  result: RunResult
  updatedAt: number | undefined
  /** REALTIME: the backend moves it about every minute; MANUAL_DEBUG: only bars written by hand. */
  feedMode: string | undefined
  interval: string | undefined
  /** When the newest bar the account took opened. */
  lastBarAt: number | undefined
  signal: string | undefined
  signalSource: string | undefined
  dataSource: string | undefined
  /** How old the bar was when it was fed, in ms; a moment's value, it does not age. */
  freshnessMs: number | undefined
  /** The backend's last realtime check and recorded recovery; absent in older accounts. */
  feedProgress?: PaperFeedProgress | undefined
  /** The backtest it continues, when it was made from one. */
  source: PaperSource | undefined
  /** On a feed's answer: whether the bar was taken; undefined on a read of the account. */
  accepted: boolean | undefined
  /** Why a bar was not taken. */
  rejectReason: 'duplicate' | 'stale' | undefined
  /** The account's settings: the fee as a fraction, the slippage in bps, the share of cash a buy uses. */
  feeRate: number | undefined
  slippageBps: number | undefined
  positionSize: number | undefined
}

const REJECT_REASONS: Readonly<Record<string, 'duplicate' | 'stale'>> = { DUPLICATE: 'duplicate', STALE: 'stale' }

/** A paper account as the backend answers it; one without an id is not one. */
export function paperSnapshotFrom(data: unknown): PaperSnapshot {
  const accountId = isRecord(data) ? textIn(data, 'accountId') : undefined
  if (!isRecord(data) || accountId === undefined) throw new TypeError('模拟盘账户响应格式无效')
  const runId = textIn(data, 'sourceBacktestRunId')
  return {
    accountId,
    symbol: textIn(data, 'symbol'),
    strategyType: textIn(data, 'strategyType'),
    status: statusIn(data),
    advisoryOnly: typeof data['advisoryOnly'] === 'boolean' ? data['advisoryOnly'] : undefined,
    initialCash: numberIn(data, 'initialCash'),
    result: resultFrom(recordAt(data, 'result')),
    updatedAt: momentIn(data, 'updatedAt'),
    feedMode: textIn(data, 'feedMode'),
    interval: textIn(data, 'interval'),
    lastBarAt: momentIn(data, 'lastBarTimestamp'),
    signal: textIn(data, 'signal'),
    signalSource: textIn(data, 'signalSource'),
    dataSource: textIn(data, 'dataSource'),
    freshnessMs: numberIn(data, 'dataFreshnessMs'),
    ...(data['feedProgress'] === undefined || data['feedProgress'] === null
      ? {}
      : { feedProgress: paperFeedProgressFrom(data['feedProgress']) }),
    source:
      runId === undefined
        ? undefined
        : { runId, dataVersion: textIn(data, 'sourceDataVersion'), codeVersion: textIn(data, 'sourceCodeVersion') },
    accepted: typeof data['accepted'] === 'boolean' ? data['accepted'] : undefined,
    rejectReason: REJECT_REASONS[textIn(data, 'rejectReason') ?? ''],
    feeRate: numberIn(data, 'feeRate'),
    slippageBps: numberIn(data, 'slippageBps'),
    positionSize: numberIn(data, 'positionSize'),
  }
}

/** One of the reader's accounts, as the list answers it: what to pick it by, not its fills. */
interface PaperAccountRow {
  accountId: string
  symbol: string | undefined
  strategyType: string | undefined
  status: PaperStatus | undefined
  feedMode: string | undefined
  interval: string | undefined
  initialCash: number | undefined
  finalCapital: number | undefined
  /** Percent, on the account's own initial cash. */
  totalReturnPct: number | undefined
  lastBarAt: number | undefined
  createdAt: number | undefined
  updatedAt: number | undefined
}

export interface PaperAccountPage {
  rows: PaperAccountRow[]
  /** How many accounts the reader has in all; more than the rows when the page is full. */
  total: number | undefined
}

/** `GET /paper-trading/accounts`: a page of the reader's accounts, newest first; a row without an id is left out. */
export function paperAccountsFrom(data: unknown): PaperAccountPage {
  if (!isRecord(data) || !Array.isArray(data['records'])) throw new TypeError('模拟盘账户列表响应格式无效')
  const rows = data['records'].flatMap((row: unknown): PaperAccountRow[] => {
    const accountId = isRecord(row) ? textIn(row, 'accountId') : undefined
    if (!isRecord(row) || accountId === undefined) return []
    return [
      {
        accountId,
        symbol: textIn(row, 'symbol'),
        strategyType: textIn(row, 'strategyType'),
        status: statusIn(row),
        feedMode: textIn(row, 'feedMode'),
        interval: textIn(row, 'interval'),
        initialCash: numberIn(row, 'initialCash'),
        finalCapital: numberIn(row, 'finalCapital'),
        totalReturnPct: numberIn(row, 'totalReturn'),
        lastBarAt: momentIn(row, 'lastBarTimestamp'),
        createdAt: momentIn(row, 'createdAt'),
        updatedAt: momentIn(row, 'updatedAt'),
      },
    ]
  })
  const total = numberIn(data, 'total')
  return { rows, total: total !== undefined && Number.isSafeInteger(total) && total >= 0 ? total : undefined }
}

/** `DELETE /paper-trading/accounts/{id}` answers with no data; anything else is not the expected answer. */
export function paperDeletedOf(data: unknown): undefined {
  if (data !== null && data !== undefined) throw new TypeError('删除模拟盘账户的响应格式无效')
  return undefined
}

/** Whether a feed moved the account on: the backend says so on every feed's answer (FR-22). */
export const advanced = (after: PaperSnapshot): boolean => after.accepted === true

export interface Holding {
  /** The market value of what is held, at the last bar's close. */
  value: number
  cash: number | undefined
  equity: number
  /** The cash spent on what is held, fees included, since the position opened; every buy counts. */
  cost: number | undefined
}

/**
 * What the account holds at its last bar; nothing when it holds nothing. Its cost is read from the
 * equity curve: the cash each point spent since the position opened (from `initialCash` when it opened
 * on the first point), so a second buy adds to it and the fees are in it. Unknown when a point on the
 * way has no cash.
 */
export function holdingOf(result: RunResult, initialCash: number | undefined): Holding | undefined {
  const points = result.equity
  const last = points.at(-1)
  if (last?.position === undefined || last.position <= 0) return undefined
  const opened = points.findLastIndex((point) => point.position === undefined || point.position <= 0) + 1
  let cost: number | undefined = 0
  let previous = opened === 0 ? initialCash : points[opened - 1]?.cash
  for (const point of points.slice(opened)) {
    if (previous === undefined || point.cash === undefined || cost === undefined) {
      cost = undefined
      break
    }
    cost += Math.max(0, previous - point.cash)
    previous = point.cash
  }
  return { value: last.position, cash: last.cash, equity: last.equity, cost }
}

/** The strategies an account can run: the backend computes their signals; a manual account trades only bars written by hand. */
export const PAPER_STRATEGIES = [
  { id: 'MANUAL', label: '手动信号' },
  { id: 'MACD', label: 'MACD' },
  { id: 'RSI', label: 'RSI' },
  { id: 'BOLLINGER', label: '布林带' },
  { id: 'KDJ', label: 'KDJ' },
] as const

export const PAPER_INTERVALS = ['1m', '5m', '15m'] as const

export interface PaperDraft {
  symbol: string
  strategy: (typeof PAPER_STRATEGIES)[number]['id']
  interval: (typeof PAPER_INTERVALS)[number]
  initialCash: string
  feePct: string
  slippageBps: string
  positionPct: string
}

export const newPaperDraft = (from?: PaperSnapshot): PaperDraft => ({
  symbol: from?.symbol ?? 'BTC-USDT',
  strategy: PAPER_STRATEGIES.find((each) => each.id === from?.strategyType)?.id ?? 'MANUAL',
  interval: PAPER_INTERVALS.find((each) => each === from?.interval) ?? '1m',
  initialCash: String(from?.initialCash ?? 10_000),
  feePct: '0.1',
  slippageBps: '5',
  positionPct: '95',
})

/** Text as a number; empty text is not 0. */
const numberOf = (text: string): number => (text.trim() === '' ? Number.NaN : Number(text))

export type PaperField = 'initialCash' | 'feePct' | 'slippageBps' | 'positionPct'

/** What is wrong with a new account's settings, as the backend checks them. */
export function paperProblems(draft: PaperDraft): Partial<Record<PaperField, string>> {
  const problems: Partial<Record<PaperField, string>> = {}
  const cash = numberOf(draft.initialCash)
  if (!Number.isFinite(cash) || cash <= 0) problems.initialCash = '初始资金须大于 0'
  const fee = numberOf(draft.feePct)
  if (!Number.isFinite(fee) || fee < 0 || fee > 10) problems.feePct = '手续费率须在 0–10% 之间'
  const slippage = numberOf(draft.slippageBps)
  if (!Number.isSafeInteger(slippage) || slippage < 0 || slippage > MAX_SLIPPAGE_BPS)
    problems.slippageBps = `滑点须为 0–${String(MAX_SLIPPAGE_BPS)} 的整数（bps）`
  const position = numberOf(draft.positionPct)
  if (!Number.isFinite(position) || position <= 0 || position > 100)
    problems.positionPct = '仓位比例须大于 0%、不超过 100%'
  return problems
}

/** The body of `POST /paper-trading/accounts`: shares as fractions. */
export const paperStartBody = (draft: PaperDraft): Readonly<Record<string, unknown>> => ({
  symbol: draft.symbol,
  strategyType: draft.strategy,
  interval: draft.interval,
  initialCash: Number(draft.initialCash),
  feeRate: Number(draft.feePct) / 100,
  slippageBps: Number(draft.slippageBps),
  positionSize: Number(draft.positionPct) / 100,
})

export type BarSignal = 'BUY' | 'HOLD' | 'SELL'

export interface DebugBar {
  open: number
  close: number
  signal: BarSignal
}

/** The body of a bar written by hand: stamped now, marked as manual so it is never taken for market data. */
export const debugBarBody = (bar: DebugBar, interval: string, at: number): Readonly<Record<string, unknown>> => ({
  timestamp: at,
  open: bar.open,
  close: bar.close,
  signal: bar.signal,
  signalLabel: `MANUAL ${bar.signal}`,
  feedMode: 'MANUAL_DEBUG',
  interval,
  signalSource: 'MANUAL',
  dataSource: 'MANUAL',
  dataFreshnessMs: 0,
})

/** Letters, digits, `_`, `.` and `-` kept; anything else becomes `_`; nothing becomes UNSPECIFIED. */
const tracePart = (value: string | number | undefined): string => {
  const text = value === undefined ? '' : String(value).trim()
  return text === '' ? 'UNSPECIFIED' : text.replaceAll(/[^A-Za-z0-9_.-]/g, '_')
}

/** What a feed asked for, when the answer does not say it. */
export interface FeedFallback {
  signal: string | undefined
  signalSource: string
  dataSource: string | undefined
  feedMode: string
  interval: string | undefined
  /** When the bar was stamped, for a bar written by hand. */
  at: number | undefined
}

const finite = (value: number | undefined): number | null =>
  value !== undefined && Number.isFinite(value) ? value : null

/**
 * The `paper_trading_signal` usage event of a feed that moved the account on (the backend's own
 * auto-feed writes the same shape): the answer's values first, then what was asked for. The trace id
 * is `paper:<account>:<pair>:<interval>:<bar time>:<signal source>:<signal>`.
 */
export function paperSignalEvent(
  snapshot: PaperSnapshot,
  fallback: FeedFallback,
  latencyMs: number,
): { symbol: string | undefined; latencyMs: number; extra: Readonly<Record<string, unknown>> } {
  const signal = snapshot.signal ?? fallback.signal
  const signalSource = snapshot.signalSource ?? fallback.signalSource
  const interval = snapshot.interval ?? fallback.interval
  const trigger = snapshot.lastBarAt ?? fallback.at
  const traceId = [
    'paper',
    tracePart(snapshot.accountId),
    tracePart(snapshot.symbol),
    tracePart(interval),
    tracePart(trigger),
    tracePart(signalSource),
    tracePart(signal),
  ].join(':')
  const { result } = snapshot
  return {
    symbol: snapshot.symbol,
    latencyMs,
    extra: {
      source: 'paper-trading',
      accountId: snapshot.accountId,
      feedMode: snapshot.feedMode ?? fallback.feedMode,
      signal: signal ?? null,
      signalSource,
      dataSource: snapshot.dataSource ?? fallback.dataSource ?? null,
      dataFreshnessMs: finite(snapshot.freshnessMs),
      interval: interval ?? null,
      advisoryOnly: snapshot.advisoryOnly ?? true,
      lastBarTimestamp: finite(snapshot.lastBarAt),
      decisionTraceId: traceId,
      decisionTriggerTimestamp: finite(trigger),
      strategyType: snapshot.strategyType ?? null,
      resultTotalReturnPct: finite(result.totalReturnPct),
      resultMaxDrawdownPct: finite(result.maxDrawdownPct),
      resultWinRatePct: finite(result.winRatePct),
      resultTotalTrades: finite(result.closedRounds),
      resultFinalCapital: finite(result.finalCapital),
    },
  }
}

const ACCOUNT_ID = /^[A-Za-z0-9_-]{1,64}$/

/** The account named in the address, when it can be one. */
export const paperAccountOf = (text: string | undefined): string | undefined =>
  text !== undefined && ACCOUNT_ID.test(text) ? text : undefined
