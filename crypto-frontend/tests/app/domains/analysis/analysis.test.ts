import { describe, expect, it } from 'vitest'

import { levelFieldsOf, signalListOf } from '@/domains/analysis/api/dto'
import { pivotLevelsFrom } from '@/domains/analysis/model/levels'
import { instantOf, modelSignalsFrom } from '@/domains/analysis/model/signals'
import { sample } from '@test/fixtures/samples'

/** The `data` of an enveloped sample. */
function dataOf(name: Parameters<typeof sample>[0]): unknown {
  const { body } = sample(name)
  return typeof body === 'object' && body !== null && 'data' in body ? body.data : undefined
}

describe('model signals [B-M7-09]', () => {
  it('keeps buys and sells, oldest first, with the timeframe the backend actually used', () => {
    const { timeframe, signals } = modelSignalsFrom(signalListOf(dataOf('analysis/signals.1m')))
    expect(timeframe).toBe('1m')
    expect(signals.map((signal) => [signal.side, new Date(signal.at).toISOString()])).toEqual([
      ['buy', '2026-10-18T00:30:00.000Z'],
      ['buy', '2026-10-18T02:00:10.000Z'],
      ['sell', '2026-10-18T02:03:30.000Z'],
    ])
    expect(signals[2]).toMatchObject({ model: 'rule-baseline', score: 0.71, gate: 'BASELINE_LOCKED' })
  })

  it('reads the time under any of its names, and skips a signal without one', () => {
    const { signals } = modelSignalsFrom({
      timeframe: '',
      items: [
        { signal: 'buy', signalTs: '2026-10-18T02:00:00Z' },
        { signal: 'SELL', timestamp: 1_760_752_800_000, modelName: 'linear', gateStatus: 'CANARY' },
        { signal: 'SELL', signalTime: '2026-10-18 02:10:00' },
        { signal: 'BUY' },
        { signal: 'HOLD', ts: '2026-10-18T02:00:00' },
        'BUY',
      ],
    })
    expect(signals.map((signal) => signal.at)).toEqual([
      1_760_752_800_000,
      Date.parse('2026-10-18T02:00:00Z'),
      Date.parse('2026-10-18T02:10:00Z'),
    ])
    expect(signals[0]).toMatchObject({ model: 'linear', gate: 'CANARY', score: undefined })
  })

  it('reads a time without a zone as UTC, and refuses one it cannot read', () => {
    expect(instantOf('2026-10-18T02:00:00')).toBe(Date.parse('2026-10-18T02:00:00Z'))
    expect(instantOf('2026-10-18T10:00:00+08:00')).toBe(Date.parse('2026-10-18T02:00:00Z'))
    expect(instantOf('soon')).toBeUndefined()
    expect(instantOf(-5)).toBeUndefined()
    expect(instantOf(' ')).toBeUndefined()
  })

  it('takes an answer without a list of signals as a failure', () => {
    expect(() => signalListOf({ items: 'none' })).toThrow(TypeError)
    expect(() => signalListOf(null)).toThrow(TypeError)
  })
})

describe('pivot levels [B-M7-09]', () => {
  it('reads the five levels under the names the backend uses', () => {
    expect(pivotLevelsFrom(levelFieldsOf(dataOf('analysis/levels.ok')))).toEqual({
      pivot: 67400,
      resistance1: 67500,
      resistance2: 67600,
      support1: 67300,
      support2: 67200,
    })
    expect(
      pivotLevelsFrom(levelFieldsOf({ pivot: 10, resistance1: 11, support1: 9, resistance2: 0, support2: 'x' })),
    ).toEqual({ pivot: 10, resistance1: 11, resistance2: undefined, support1: 9, support2: undefined })
  })

  it('takes an answer that is not an object as a failure', () => {
    expect(() => levelFieldsOf('levels')).toThrow(TypeError)
  })
})
