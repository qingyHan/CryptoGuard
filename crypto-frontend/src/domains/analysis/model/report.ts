/**
 * The comprehensive report of one pair (`GET /analysis/report/{symbol}`, AnalysisService): trend,
 * indicators, pivot levels, sentiment, volatility and anomalies. The backend writes its directions and
 * sentiment in Chinese; they are read into a closed set here. Where the backend lacked the candles for
 * an indicator it answers with placeholders (MACD 0, KDJ 50/50/50, Bollinger 0) — those are read as
 * "not enough samples", not as values.
 */
import { isRecord, momentIn, numberIn, recordAt, recordsIn, textIn, type Fields } from '@/shared/lib/fields'

export type Direction = 'up' | 'down' | 'sideways'

const DIRECTIONS: Readonly<Record<string, Direction>> = {
  上涨: 'up',
  UP: 'up',
  BULLISH: 'up',
  下跌: 'down',
  DOWN: 'down',
  BEARISH: 'down',
  震荡: 'sideways',
  SIDEWAYS: 'sideways',
  NEUTRAL: 'sideways',
  FLAT: 'sideways',
}

export const directionOfText = (text: string | undefined): Direction | undefined =>
  text === undefined ? undefined : (DIRECTIONS[text.toUpperCase()] ?? DIRECTIONS[text])

export const DIRECTION_TEXT: Readonly<Record<Direction, string>> = {
  up: '上涨',
  down: '下跌',
  sideways: '震荡',
}

/** The backend's sentiment labels (AnalysisService: by score ≥75, ≥60, ≤25, ≤40, otherwise neutral). */
export type Sentiment = 'extreme-greed' | 'optimistic' | 'neutral' | 'pessimistic' | 'extreme-fear'

const SENTIMENTS: Readonly<Record<string, Sentiment>> = {
  极度贪婪: 'extreme-greed',
  乐观: 'optimistic',
  看涨: 'optimistic',
  BULLISH: 'optimistic',
  中性: 'neutral',
  NEUTRAL: 'neutral',
  悲观: 'pessimistic',
  看跌: 'pessimistic',
  BEARISH: 'pessimistic',
  极度恐慌: 'extreme-fear',
}

export const SENTIMENT_TEXT: Readonly<Record<Sentiment, string>> = {
  'extreme-greed': '极度贪婪',
  optimistic: '乐观',
  neutral: '中性',
  pessimistic: '悲观',
  'extreme-fear': '极度恐慌',
}

export interface Driver {
  name: string
  /** Its weighted part of the score. */
  contribution: number | undefined
  value: number | undefined
  direction: Direction | undefined
}

interface Macd {
  dif: number
  dea: number
  /** The bar (the backend's `macd` key). */
  histogram: number
}

export interface Bollinger {
  upper: number
  middle: number
  lower: number
  /** Width relative to the middle band, as the backend gives it. */
  bandwidth: number | undefined
}

export interface Kdj {
  k: number
  d: number
  j: number
}

interface PriceAnomaly {
  at: number | undefined
  kind: string | undefined
  price: number | undefined
  /** The backend's text with its own `%` (`0.0107%`). */
  change: string | undefined
  zScore: number | undefined
}

interface VolumeAnomaly {
  at: number | undefined
  kind: string | undefined
  volume: number | undefined
  average: number | undefined
}

export interface Report {
  generatedAt: number | undefined
  price: number | undefined
  trend: {
    direction: Direction | undefined
    /** The backend's own word, when it is not one of the known ones. */
    rawDirection: string | undefined
    /** 75 when the averages line up, 40 otherwise (AnalysisService). */
    strength: number | undefined
    /** Price against the 20-period average, as a share. */
    fromMa20: number | undefined
  }
  /** Undefined where the backend lacked the candles (see the module comment). */
  rsi: number | undefined
  macd: Macd | undefined
  macdSignal: string | undefined
  bollinger: Bollinger | undefined
  bollingerPosition: string | undefined
  kdj: Kdj | undefined
  levels: {
    resistance2: number | undefined
    resistance1: number | undefined
    pivot: number | undefined
    support1: number | undefined
    support2: number | undefined
    /** Distances from the price, in percent, as the backend works them out. */
    toResistance: number | undefined
    toSupport: number | undefined
  }
  sentiment: {
    label: Sentiment | undefined
    rawLabel: string | undefined
    score: number | undefined
    signal: string | undefined
    drivers: readonly Driver[]
  }
  volatility: {
    /** Shares, not percent. */
    current: number | undefined
    average: number | undefined
    riskLevel: string | undefined
  }
  anomalies: {
    method: string | undefined
    windowMinutes: number | undefined
    total: number | undefined
    price: readonly PriceAnomaly[]
    volume: readonly VolumeAnomaly[]
  }
}

const positive = (value: number | undefined): number | undefined =>
  value !== undefined && value > 0 ? value : undefined

function macdOf(fields: Fields): Macd | undefined {
  const dif = numberIn(fields, 'dif', 'DIF')
  const dea = numberIn(fields, 'dea', 'DEA')
  const histogram = numberIn(fields, 'histogram', 'macd', 'MACD')
  if (dif === undefined || dea === undefined || histogram === undefined) return undefined
  return dif === 0 && dea === 0 && histogram === 0 ? undefined : { dif, dea, histogram }
}

function bollingerOf(fields: Fields): Bollinger | undefined {
  const upper = positive(numberIn(fields, 'upper'))
  const middle = positive(numberIn(fields, 'middle'))
  const lower = positive(numberIn(fields, 'lower'))
  if (upper === undefined || middle === undefined || lower === undefined) return undefined
  return { upper, middle, lower, bandwidth: numberIn(fields, 'bandwidth') }
}

function kdjOf(fields: Fields): Kdj | undefined {
  const k = numberIn(fields, 'k', 'K')
  const d = numberIn(fields, 'd', 'D')
  const j = numberIn(fields, 'j', 'J')
  if (k === undefined || d === undefined || j === undefined) return undefined
  return k === 50 && d === 50 && j === 50 ? undefined : { k, d, j }
}

function driverOf(fields: Fields): Driver[] {
  const name = textIn(fields, 'name')
  if (name === undefined) return []
  return [
    {
      name,
      contribution: numberIn(fields, 'contribution'),
      value: numberIn(fields, 'value'),
      direction: directionOfText(textIn(fields, 'direction')),
    },
  ]
}

/** GET /analysis/report/{symbol}. */
export function reportFrom(data: unknown): Report {
  if (!isRecord(data)) throw new TypeError('The report is not an object.')
  const trend = recordAt(data, 'trend')
  const indicators = recordAt(data, 'indicators')
  const levels = recordAt(data, 'levels')
  const sentiment = recordAt(data, 'sentiment')
  const volatility = recordAt(data, 'volatility')
  const anomalies = recordAt(data, 'anomalies')
  const macd = recordAt(indicators, 'macd')
  const bollinger = recordAt(indicators, 'bollinger')
  const price = positive(numberIn(trend, 'currentPrice')) ?? positive(numberIn(levels, 'currentPrice'))
  const ma20 = positive(numberIn(trend, 'ma20'))
  const rawDirection = textIn(trend, 'direction', 'trend')
  const rawLabel = textIn(sentiment, 'sentiment')
  const rsi = numberIn(indicators, 'rsi', 'RSI')
  return {
    generatedAt: momentIn(data, 'generatedAt'),
    price,
    trend: {
      direction: directionOfText(rawDirection),
      rawDirection,
      strength: numberIn(trend, 'strength'),
      fromMa20: price !== undefined && ma20 !== undefined ? (price - ma20) / ma20 : undefined,
    },
    rsi: rsi !== undefined && rsi >= 0 && rsi <= 100 ? rsi : undefined,
    macd: macdOf(macd),
    macdSignal: textIn(macd, 'signal'),
    bollinger: bollingerOf(bollinger),
    bollingerPosition: textIn(bollinger, 'position'),
    kdj: kdjOf(recordAt(indicators, 'kdj')),
    levels: {
      resistance2: positive(numberIn(levels, 'resistance2')),
      resistance1: positive(numberIn(levels, 'resistance', 'resistance1')),
      pivot: positive(numberIn(levels, 'pivotPoint', 'pivot')),
      support1: positive(numberIn(levels, 'support', 'support1')),
      support2: positive(numberIn(levels, 'support2')),
      toResistance: numberIn(levels, 'distanceToResistance'),
      toSupport: numberIn(levels, 'distanceToSupport'),
    },
    sentiment: {
      label: rawLabel === undefined ? undefined : (SENTIMENTS[rawLabel] ?? SENTIMENTS[rawLabel.toUpperCase()]),
      rawLabel,
      score: numberIn(sentiment, 'score', 'sentimentScore'),
      signal: textIn(sentiment, 'signal'),
      drivers: recordsIn(sentiment, 'drivers').flatMap(driverOf),
    },
    volatility: {
      current: numberIn(volatility, 'currentVolatility', 'volatility'),
      average: numberIn(volatility, 'averageVolatility', 'average'),
      riskLevel: textIn(volatility, 'riskLevel'),
    },
    anomalies: {
      method: textIn(anomalies, 'method'),
      windowMinutes: numberIn(anomalies, 'windowMinutes'),
      total: numberIn(anomalies, 'totalAnomalies'),
      price: recordsIn(anomalies, 'priceAnomalies').map((row) => ({
        at: momentIn(row, 'timestamp', 'ts'),
        kind: textIn(row, 'type'),
        price: numberIn(row, 'price'),
        change: textIn(row, 'return'),
        zScore: numberIn(row, 'zScore'),
      })),
      volume: recordsIn(anomalies, 'volumeAnomalies').map((row) => ({
        at: momentIn(row, 'timestamp', 'ts'),
        kind: textIn(row, 'type'),
        volume: numberIn(row, 'volume'),
        average: numberIn(row, 'avgVolume'),
      })),
    },
  }
}

export type RsiZone = 'overbought' | 'oversold' | 'neutral'

/** RSI(14): above 70 overbought, below 30 oversold. */
export const rsiZoneOf = (rsi: number): RsiZone => (rsi > 70 ? 'overbought' : rsi < 30 ? 'oversold' : 'neutral')

export type BandZone = 'above' | 'below' | 'inside'

/** Where the price stands against the Bollinger bands. */
export const bandZoneOf = (price: number, bands: Bollinger): BandZone =>
  price >= bands.upper ? 'above' : price <= bands.lower ? 'below' : 'inside'

export type KdjZone = 'overbought' | 'oversold' | 'golden' | 'dead'

/** KDJ(9,3,3): J above 80 overbought, below 20 oversold; otherwise K over D is a golden cross. */
export const kdjZoneOf = (kdj: Kdj): KdjZone =>
  kdj.j > 80 ? 'overbought' : kdj.j < 20 ? 'oversold' : kdj.k > kdj.d ? 'golden' : 'dead'
