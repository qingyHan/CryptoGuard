/**
 * The result of a run of the trading engine (`BacktestResult`), shared by backtests and paper trading:
 * the metrics, every fill and the equity curve. The backend's definitions: a signal on one bar fills at
 * the next bar's open; `totalTrades` counts closed rounds (sells), not fills; drawdown is measured from
 * the initial capital up; Sharpe and Sortino use per-bar returns and a risk-free rate of 0; a profit
 * factor without a losing round is null (there is nothing to divide by). Percentages are percentages.
 */
import { isRecord, momentIn, numberIn, recordsIn, textIn, type Fields } from '@/shared/lib/fields'

export interface Fill {
  at: number | undefined
  side: 'BUY' | 'SELL'
  price: number | undefined
  quantity: number | undefined
  /** Only a sell closes a round and has a profit. */
  profit: number | undefined
  /** The strategy's reading that led to it: 「MACD=-50.91 Signal=-52.42」「FINAL CLOSE」. */
  signal: string | undefined
  /** Paper execution provenance; older fills and backtests may not have it. */
  calculation?: { mode: 'realtime' | 'recovery' | 'debug' | undefined; at: number | undefined } | undefined
}

export interface EquityPoint {
  at: number
  equity: number
  cash: number | undefined
  /** The market value of what is held. */
  position: number | undefined
}

export interface RunResult {
  strategyName: string | undefined
  totalReturnPct: number | undefined
  annualizedReturnPct: number | undefined
  finalCapital: number | undefined
  maxDrawdownPct: number | undefined
  sharpe: number | undefined
  sortino: number | undefined
  calmar: number | undefined
  /** Gross profit over gross loss of the closed rounds. */
  profitFactor: number | undefined
  /**
   * No round closed at a loss, so there is no profit factor: the backend writes null for it, or leaves
   * the null out of the answer, with winning rounds and no losing one.
   */
  noLosingRound: boolean
  closedRounds: number | undefined
  winningRounds: number | undefined
  losingRounds: number | undefined
  winRatePct: number | undefined
  avgProfitPct: number | undefined
  avgLossPct: number | undefined
  totalFees: number | undefined
  totalSlippage: number | undefined
  fills: readonly Fill[]
  equity: readonly EquityPoint[]
}

function fillFrom(fields: Fields): Fill | undefined {
  const type = textIn(fields, 'type')?.toUpperCase()
  if (type !== 'BUY' && type !== 'SELL') return undefined
  return {
    at: momentIn(fields, 'timestamp'),
    side: type,
    price: numberIn(fields, 'price'),
    quantity: numberIn(fields, 'quantity'),
    profit: type === 'SELL' ? numberIn(fields, 'profit') : undefined,
    signal: textIn(fields, 'signal'),
    ...(textIn(fields, 'calculationMode') === undefined && momentIn(fields, 'calculatedAt') === undefined
      ? {}
      : {
          calculation: {
            mode: CALCULATION_MODES.get(textIn(fields, 'calculationMode') ?? ''),
            at: momentIn(fields, 'calculatedAt'),
          },
        }),
  }
}

const CALCULATION_MODES: ReadonlyMap<string, NonNullable<Fill['calculation']>['mode']> = new Map([
  ['REALTIME', 'realtime'],
  ['RECOVERY', 'recovery'],
  ['MANUAL_DEBUG', 'debug'],
])

function pointFrom(fields: Fields): EquityPoint | undefined {
  const at = momentIn(fields, 'timestamp')
  const equity = numberIn(fields, 'equity')
  if (at === undefined || equity === undefined) return undefined
  return { at, equity, cash: numberIn(fields, 'cash'), position: numberIn(fields, 'position') }
}

/** A run's result as the backend writes it; anything but an object is not one. */
export function resultFrom(data: unknown): RunResult {
  if (!isRecord(data)) throw new TypeError('The run result is not an object.')
  return {
    strategyName: textIn(data, 'strategyName'),
    totalReturnPct: numberIn(data, 'totalReturn'),
    annualizedReturnPct: numberIn(data, 'annualizedReturn'),
    finalCapital: numberIn(data, 'finalCapital'),
    maxDrawdownPct: numberIn(data, 'maxDrawdown'),
    sharpe: numberIn(data, 'sharpeRatio'),
    sortino: numberIn(data, 'sortinoRatio'),
    calmar: numberIn(data, 'calmarRatio'),
    profitFactor: numberIn(data, 'profitFactor'),
    noLosingRound:
      ('profitFactor' in data && data['profitFactor'] === null) ||
      (numberIn(data, 'profitFactor') === undefined &&
        numberIn(data, 'losingTrades') === 0 &&
        (numberIn(data, 'winningTrades') ?? 0) > 0),
    closedRounds: numberIn(data, 'totalTrades'),
    winningRounds: numberIn(data, 'winningTrades'),
    losingRounds: numberIn(data, 'losingTrades'),
    winRatePct: numberIn(data, 'winRate'),
    avgProfitPct: numberIn(data, 'avgProfit'),
    avgLossPct: numberIn(data, 'avgLoss'),
    totalFees: numberIn(data, 'totalFees'),
    totalSlippage: numberIn(data, 'totalSlippage'),
    fills: recordsIn(data, 'trades').flatMap((row) => fillFrom(row) ?? []),
    equity: recordsIn(data, 'equityCurve')
      .flatMap((row) => pointFrom(row) ?? [])
      .toSorted((a, b) => a.at - b.at),
  }
}

/**
 * How far below its peak the equity is at each point, in percent (0 or negative); the peak starts at
 * the initial capital, as the backend measures the largest drawdown.
 */
export function drawdownOf(equity: readonly EquityPoint[], initial: number): { at: number; value: number }[] {
  let peak = initial
  return equity.map((point) => {
    peak = Math.max(peak, point.equity)
    return { at: point.at, value: peak > 0 ? (point.equity / peak - 1) * 100 : 0 }
  })
}

/** The return of `equity` over `initial`, in percent; unknown when there is no capital to compare with. */
export const returnOf = (equity: number, initial: number): number | undefined =>
  initial > 0 ? (equity / initial - 1) * 100 : undefined

/** The fills and the closed rounds among them, the two counts a result table shows side by side. */
export function fillCounts(result: RunResult): { fills: number; rounds: number } {
  return { fills: result.fills.length, rounds: result.fills.filter((fill) => fill.side === 'SELL').length }
}
