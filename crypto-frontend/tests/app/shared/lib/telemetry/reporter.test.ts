import { describe, expect, it } from 'vitest'

import { ApiError } from '@/shared/lib/errors'
import { createErrorReporter, type FrontendError } from '@/shared/lib/telemetry'

function reporterAt(start = 1_000_000) {
  let now = start
  const sent: FrontendError[] = []
  const reporter = createErrorReporter({
    now: () => now,
    url: () => 'https://cryptoguard.test/market',
    userAgent: 'test-agent',
    send: (record) => {
      sent.push(record)
    },
  })
  return {
    reporter,
    sent,
    advance: (ms: number) => {
      now += ms
    },
  }
}

/** A new error object each time: the same failure happening again. */
const failure = (): Error => new Error('render failed')

describe('frontend error reports', () => {
  it('records where, what, the stack, the page, the browser and when', () => {
    const { reporter, sent } = reporterAt()
    const error = new TypeError('quote is undefined')
    const record = reporter.report('panel:最新报价', error, { componentStack: 'at Quote' })
    expect(record).toEqual({
      id: 1,
      scope: 'panel:最新报价',
      message: 'TypeError: quote is undefined',
      stack: error.stack,
      extra: { componentStack: 'at Quote' },
      url: 'https://cryptoguard.test/market',
      userAgent: 'test-agent',
      at: 1_000_000,
    })
    expect(sent).toEqual([record])
  })

  it('numbers its records, so two of the same failure in one millisecond stay apart', () => {
    const { reporter } = reporterAt()
    reporter.report('react', failure())
    reporter.report('react', failure())
    expect(reporter.recent().map((record) => record.id)).toEqual([1, 2])
  })

  it('describes a rejection it cannot write as JSON (a cycle, a BigInt) instead of failing itself', () => {
    const { reporter, sent } = reporterAt()
    const cyclic: Record<string, unknown> = { name: 'loop' }
    cyclic['self'] = cyclic
    expect(reporter.report('promise', cyclic).message).toBe('[object Object]')
    expect(reporter.report('promise', 10n).message).toBe('[object BigInt]')
    expect(sent).toHaveLength(2)
  })

  it('keeps every detail plain JSON, writing as text what cannot be', () => {
    const { reporter } = reporterAt()
    const cyclic: Record<string, unknown> = {}
    cyclic['self'] = cyclic
    const record = reporter.report('react', failure(), { count: 3n, loop: cyclic, place: { row: 2 } })
    expect(record.extra).toEqual({ count: '[object BigInt]', loop: '[object Object]', place: { row: 2 } })
    expect(() => JSON.stringify(record)).not.toThrow()
  })

  it('keeps the record when sending it fails, and does not throw', () => {
    const reporter = createErrorReporter({
      now: () => 0,
      url: () => '/',
      userAgent: 'test-agent',
      send: () => {
        throw new TypeError('beacon refused')
      },
    })
    expect(() => reporter.report('window', failure())).not.toThrow()
    expect(reporter.recent()).toHaveLength(1)
  })

  it('carries a request failure’s endpoint and trace id, to match the backend’s logs', () => {
    const { reporter } = reporterAt()
    const record = reporter.report(
      'route',
      new ApiError({
        kind: 'server',
        endpoint: 'GET /market/price',
        message: 'diagnostics',
        status: 502,
        traceId: 't-9',
      }),
    )
    expect(record.extra).toEqual({ kind: 'server', endpoint: 'GET /market/price', status: 502, traceId: 't-9' })
  })

  it('keeps a repeat within ten seconds but does not send it again; after that it sends again [A-R7-35]', () => {
    const { reporter, sent, advance } = reporterAt()
    reporter.report('react', failure())
    advance(9_999)
    reporter.report('react', failure())
    expect(sent).toHaveLength(1)
    expect(reporter.recent()).toHaveLength(2)
    advance(1)
    reporter.report('react', failure())
    expect(sent).toHaveLength(2)
    // Another place is another failure.
    reporter.report('window', failure())
    expect(sent).toHaveLength(3)
  })

  it('reports one error object once, however many catchers it reaches', () => {
    const { reporter, sent } = reporterAt()
    const error = new Error('once')
    reporter.report('panel:行情', error)
    reporter.report('react', error)
    expect(sent).toHaveLength(1)
    expect(reporter.recent()).toHaveLength(1)
  })

  it('keeps the last fifty, oldest first [A-R7-35]', () => {
    const { reporter, advance } = reporterAt()
    for (let index = 0; index < 55; index += 1) {
      reporter.report('promise', `rejected ${String(index)}`)
      advance(1)
    }
    const recent = reporter.recent()
    expect(recent).toHaveLength(50)
    expect(recent[0]?.message).toBe('rejected 5')
    expect(recent.at(-1)?.message).toBe('rejected 54')
  })

  it('sends nothing when no destination is given', () => {
    const reporter = createErrorReporter({ now: () => 0, url: () => '/', userAgent: 'ua' })
    expect(reporter.report('window', 'boom').message).toBe('boom')
    expect(reporter.recent()).toHaveLength(1)
  })
})
