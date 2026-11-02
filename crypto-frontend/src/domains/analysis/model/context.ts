/**
 * The market around one pair: how it moves with others (`/analysis/correlation`), the flow of its coins
 * to and from exchanges on chain (`/analysis/onchain/exchange-flow`, evidence score and label coverage
 * included), and the attribution of a backtest run (`/analysis/attribution/{runId}`).
 */
import {
  countIn,
  isRecord,
  momentIn,
  numberIn,
  recordAt,
  recordsIn,
  textIn,
  textsIn,
  type Fields,
} from '@/shared/lib/fields'

/** The backend refuses more pairs than this in one correlation request. */
export const MAX_CORRELATION_SYMBOLS = 20

export interface Correlation {
  /** The labels of the rows and columns, as the backend answers them (base assets: `BTC`). */
  labels: readonly string[]
  /** Pearson coefficients, −1 to 1; a cell the backend left out is undefined. */
  matrix: readonly (readonly (number | undefined)[])[]
}

/** GET /analysis/correlation. The labels must match the matrix, or it is not one. */
export function correlationFrom(data: unknown): Correlation {
  if (!isRecord(data)) throw new TypeError('The correlation is not an object.')
  const rows = data['matrix']
  const labels = textsIn(data, 'symbols')
  if (!Array.isArray(rows) || rows.length !== labels.length) {
    throw new TypeError('The correlation matrix does not match its labels.')
  }
  const matrix = rows.map((row: unknown) => {
    if (!Array.isArray(row) || row.length !== labels.length) throw new TypeError('A correlation row is not square.')
    return row.map((cell: unknown) =>
      typeof cell === 'number' && Number.isFinite(cell) && cell >= -1 && cell <= 1 ? cell : undefined,
    )
  })
  return { labels, matrix }
}

/** Evidence grades of the flow (AnalysisAdvancedController), weakest last. */
export const EVIDENCE_GRADE_TEXT: Readonly<Record<string, string>> = {
  STRONG: '强',
  MODERATE: '中',
  WEAK: '弱',
  INSUFFICIENT_EVIDENCE: '证据不足',
  NO_EVIDENCE: '无证据',
}

interface FlowWindow {
  start: number | undefined
  signal: string | undefined
  /** Into exchanges is positive. */
  netflowUsd: number | undefined
  chain: string | undefined
  /** Share (0–1). */
  confidence: number | undefined
}

export interface ExchangeFlow {
  status: string | undefined
  recentHours: number | undefined
  /** Into exchanges is positive: potential selling. */
  netflowUsd: number | undefined
  inflowUsd: number | undefined
  outflowUsd: number | undefined
  whaleCount: number | undefined
  transferCount: number | undefined
  latestSignal: string | undefined
  /** Share of transfers whose addresses carry a label (0–1). */
  labelCoverage: number | undefined
  evidenceScore: number | undefined
  evidenceGrade: string | undefined
  evidenceReasons: readonly string[]
  source: string | undefined
  /** Newest first. */
  windows: readonly FlowWindow[]
}

function windowOf(row: Fields): FlowWindow {
  return {
    start: momentIn(row, 'window_start', 'windowStart'),
    signal: textIn(row, 'latest_signal', 'signal', 'latestSignal'),
    netflowUsd: numberIn(row, 'netflow_usd', 'netflowUsd'),
    chain: textIn(row, 'top_chain', 'topChain'),
    confidence: numberIn(row, 'confidence'),
  }
}

/** GET /analysis/onchain/exchange-flow. */
export function exchangeFlowFrom(data: unknown): ExchangeFlow {
  if (!isRecord(data)) throw new TypeError('The exchange flow is not an object.')
  const summary = recordAt(data, 'summary')
  const coverage = recordAt(data, 'labelCoverage')
  const evidence = recordAt(data, 'evidenceScore')
  return {
    status: textIn(summary, 'status'),
    recentHours: numberIn(data, 'recentHours') ?? numberIn(summary, 'recentHours'),
    netflowUsd: numberIn(summary, 'netflow_usd', 'netflowUsd'),
    inflowUsd: numberIn(summary, 'inflow_usd', 'inflowUsd'),
    outflowUsd: numberIn(summary, 'outflow_usd', 'outflowUsd'),
    whaleCount: countIn(summary, 'whale_count', 'whaleCount'),
    transferCount: countIn(summary, 'transfer_count', 'transferCount'),
    latestSignal: textIn(summary, 'latest_signal', 'latestSignal'),
    labelCoverage: numberIn(coverage, 'label_coverage', 'labelCoverage'),
    evidenceScore: numberIn(evidence, 'score'),
    evidenceGrade: textIn(evidence, 'grade'),
    evidenceReasons: textsIn(evidence, 'reasons'),
    source: textIn(data, 'evidenceSource'),
    windows: recordsIn(data, 'items')
      .map(windowOf)
      .toSorted((a, b) => (b.start ?? 0) - (a.start ?? 0)),
  }
}

interface SignalContribution {
  signal: string
  count: number | undefined
  profit: number | undefined
  /** Percent. */
  winRate: number | undefined
}

export interface Attribution {
  runId: string
  /** Percent of the initial cash. */
  totalReturn: number | undefined
  /** Percent from the peak, positive. */
  maxDrawdown: number | undefined
  sharpe: number | undefined
  tradeCount: number | undefined
  winningTrades: number | undefined
  losingTrades: number | undefined
  /** Percent. */
  winRate: number | undefined
  profitFactor: number | undefined
  grossProfit: number | undefined
  grossLoss: number | undefined
  totalFees: number | undefined
  totalSlippage: number | undefined
  pnl: { min: number | undefined; p50: number | undefined; p90: number | undefined; max: number | undefined }
  bySignal: readonly SignalContribution[]
}

/** GET /analysis/attribution/{runId}. Only the sells of the run are counted (the backend's rule). */
export function attributionFrom(data: unknown): Attribution {
  if (!isRecord(data)) throw new TypeError('The attribution is not an object.')
  const runId = textIn(data, 'runId')
  if (runId === undefined) throw new TypeError('The attribution names no run.')
  const pnl = recordAt(data, 'pnlStats')
  return {
    runId,
    totalReturn: numberIn(data, 'totalReturn'),
    maxDrawdown: numberIn(data, 'maxDrawdown'),
    sharpe: numberIn(data, 'sharpeRatio'),
    tradeCount: countIn(data, 'tradeCount'),
    winningTrades: countIn(data, 'winningTrades'),
    losingTrades: countIn(data, 'losingTrades'),
    winRate: numberIn(data, 'winRate'),
    profitFactor: numberIn(data, 'profitFactor'),
    grossProfit: numberIn(data, 'grossProfit'),
    grossLoss: numberIn(data, 'grossLoss'),
    totalFees: numberIn(data, 'totalFees'),
    totalSlippage: numberIn(data, 'totalSlippage'),
    pnl: {
      min: numberIn(pnl, 'min'),
      p50: numberIn(pnl, 'p50'),
      p90: numberIn(pnl, 'p90'),
      max: numberIn(pnl, 'max'),
    },
    bySignal: recordsIn(data, 'profitBySignal').flatMap((row) => {
      const signal = textIn(row, 'signal')
      return signal === undefined
        ? []
        : [{ signal, count: countIn(row, 'count'), profit: numberIn(row, 'profit'), winRate: numberIn(row, 'winRate') }]
    }),
  }
}
