/**
 * Multi-timeframe confluence (`GET /analysis/timeframe/confluence`, AnalysisService): the expected
 * timeframes 1m, 5m, 15m and 1h, each weighed for direction; fewer than two available is
 * INSUFFICIENT_DATA whatever the confidence says. Risk flags are machine words, said here in Chinese.
 */
import { countIn, isRecord, momentIn, numberIn, recordsIn, textIn, textsIn, type Fields } from '@/shared/lib/fields'
import { directionOfText, type Direction } from './report'

export const CONFLUENCE_TEXT: Readonly<Record<string, string>> = {
  STRONG_CONFLUENCE: '强共振',
  CONFLUENCE: '共振',
  DIVERGENCE: '背离',
  CONFLICT: '冲突',
  MIXED: '混合',
  INSUFFICIENT_DATA: '数据不足',
}

interface TimeframeReading {
  timeframe: string
  direction: Direction | undefined
  strength: number | undefined
  rsi: number | undefined
  macd: number | undefined
  /** Volatility, as the feature snapshot gives it. */
  volatility: number | undefined
  latestAt: number | undefined
}

export interface Confluence {
  status: string | undefined
  signal: string | undefined
  dominant: Direction | undefined
  /** 0–100. */
  confidence: number | undefined
  /** −1 (all bearish) to 1 (all bullish). */
  alignment: number | undefined
  available: number | undefined
  expected: number | undefined
  missing: readonly string[]
  riskFlags: readonly string[]
  timeframes: readonly TimeframeReading[]
  latestAt: number | undefined
}

function timeframeOf(fields: Fields): TimeframeReading[] {
  const timeframe = textIn(fields, 'timeframe')
  if (timeframe === undefined) return []
  return [
    {
      timeframe,
      direction: directionOfText(textIn(fields, 'direction')),
      strength: numberIn(fields, 'strength'),
      rsi: numberIn(fields, 'rsi'),
      macd: numberIn(fields, 'macd'),
      volatility: numberIn(fields, 'vol', 'volatility'),
      latestAt: momentIn(fields, 'latestTs', 'latest_ts'),
    },
  ]
}

/** GET /analysis/timeframe/confluence. */
export function confluenceFrom(data: unknown): Confluence {
  if (!isRecord(data)) throw new TypeError('The confluence is not an object.')
  return {
    status: textIn(data, 'status'),
    signal: textIn(data, 'signal'),
    dominant: directionOfText(textIn(data, 'dominantDirection')),
    confidence: numberIn(data, 'confidence'),
    alignment: numberIn(data, 'alignmentScore'),
    available: countIn(data, 'availableCount'),
    expected: countIn(data, 'expectedCount'),
    missing: textsIn(data, 'missingTimeframes'),
    riskFlags: textsIn(data, 'riskFlags'),
    timeframes: recordsIn(data, 'timeframes').flatMap(timeframeOf),
    latestAt: momentIn(data, 'latestTs'),
  }
}

/** A risk flag in words: `5m:OVERBOUGHT`, `MISSING_TIMEFRAMES=5m,15m`, `LOW_CONFIDENCE`… */
export function riskFlagText(flag: string): string {
  const [head = '', tail = ''] = flag.split('=')
  if (head === 'MISSING_TIMEFRAMES') return `缺少周期：${tail.split(',').filter(Boolean).join('、')}`
  const [timeframe, kind] = flag.includes(':') ? flag.split(':') : [undefined, flag]
  const words: Readonly<Record<string, string>> = {
    OVERBOUGHT: '超买（RSI ≥ 70）',
    OVERSOLD: '超卖（RSI ≤ 30）',
    SHORT_TERM_DIVERGENCE: '短周期与长周期方向相反',
    LOW_CONFIDENCE: '共振置信度低于 45',
  }
  const word = kind === undefined ? undefined : words[kind]
  if (word === undefined) return flag
  return timeframe === undefined ? word : `${timeframe} ${word}`
}
