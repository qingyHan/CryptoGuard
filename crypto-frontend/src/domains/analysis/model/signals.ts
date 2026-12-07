/**
 * Trading signals of the model in force (the backend gate's active write path). Only buys and sells
 * are kept; holds say nothing to mark on a chart. The backend serves signals for 1m, 5m, 15m and 1h
 * only and refuses any other timeframe (FR-24), so they are not asked for.
 */

import contract from '../../../../../crypto-api-service/src/main/resources/contracts/model-timeframes.json' with { type: 'json' }

export const SIGNAL_TIMEFRAMES: readonly string[] = contract.timeframes
export const DEFAULT_SIGNAL_TIMEFRAME = contract.defaultRead

export const servesSignals = (timeframe: string): boolean => SIGNAL_TIMEFRAMES.includes(timeframe)

export interface Signal {
  /** When the signal was given (epoch ms). */
  at: number
  side: 'buy' | 'sell'
  model: string | undefined
  /** The model's score, when it gives one. */
  score: number | undefined
  /** The model gate's state, as the backend names it. */
  gate: string | undefined
}

export interface ModelSignals {
  /** The timeframe the signals are for, as the backend says; undefined when it does not say. */
  timeframe: string | undefined
  /** Oldest first. */
  signals: readonly Signal[]
}

const TIME_FIELDS = ['ts', 'signal_ts', 'signalTs', 'timestamp', 'signalTime'] as const

function fieldOf(value: object, name: string): unknown {
  return name in value ? Object.getOwnPropertyDescriptor(value, name)?.value : undefined
}

/** A time as the backend writes it: epoch ms, or ISO text where text without a zone means UTC. */
export function instantOf(value: unknown): number | undefined {
  if (typeof value === 'number') return Number.isSafeInteger(value) && value > 0 ? value : undefined
  if (typeof value !== 'string' || value.trim() === '') return undefined
  const text = value.trim().replace(' ', 'T')
  const zoned = /[zZ]$|[+-]\d{2}:?\d{2}$/.test(text) ? text : `${text}Z`
  const parsed = Date.parse(zoned)
  return Number.isNaN(parsed) ? undefined : parsed
}

function textOf(value: object, ...names: readonly string[]): string | undefined {
  for (const name of names) {
    const raw = fieldOf(value, name)
    if (typeof raw === 'string' && raw.trim() !== '') return raw.trim()
  }
  return undefined
}

function signalOf(value: unknown): Signal | undefined {
  if (typeof value !== 'object' || value === null) return undefined
  const side = textOf(value, 'signal')?.toUpperCase()
  if (side !== 'BUY' && side !== 'SELL') return undefined
  const at = TIME_FIELDS.map((name) => instantOf(fieldOf(value, name))).find((time) => time !== undefined)
  if (at === undefined) return undefined
  const score = fieldOf(value, 'score')
  return {
    at,
    side: side === 'BUY' ? 'buy' : 'sell',
    model: textOf(value, 'model_name', 'modelName'),
    score: typeof score === 'number' && Number.isFinite(score) ? score : undefined,
    gate: textOf(value, 'gate_status', 'gateStatus'),
  }
}

export function modelSignalsFrom(raw: { timeframe: unknown; items: readonly unknown[] }): ModelSignals {
  const signals = raw.items.flatMap((item) => {
    const signal = signalOf(item)
    return signal === undefined ? [] : [signal]
  })
  return {
    timeframe: typeof raw.timeframe === 'string' && raw.timeframe !== '' ? raw.timeframe : undefined,
    signals: signals.toSorted((a, b) => a.at - b.at),
  }
}
