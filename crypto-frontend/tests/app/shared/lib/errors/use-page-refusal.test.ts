import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { ApiError, usePageRefusal } from '@/shared/lib/errors'

interface Read {
  isError: boolean
  error: unknown
  errorUpdatedAt: number
  dataUpdatedAt: number
}

const forbidden = new ApiError({ kind: 'forbidden', endpoint: 'GET /x', message: 'Access Denied', status: 403 })
const broken = new ApiError({ kind: 'server', endpoint: 'GET /x', message: 'boom', status: 500 })

const read = (dataUpdatedAt: number): Read => ({ isError: false, error: null, errorUpdatedAt: 0, dataUpdatedAt })
const refusedAt = (at: number, dataUpdatedAt = 0): Read => ({
  isError: true,
  error: forbidden,
  errorUpdatedAt: at,
  dataUpdatedAt,
})
const failedAt = (at: number, dataUpdatedAt = 0): Read => ({
  isError: true,
  error: broken,
  errorUpdatedAt: at,
  dataUpdatedAt,
})

interface Props {
  reads: Read[]
  liftedBy?: Read[]
}

function render(initial: Props) {
  return renderHook(({ reads, liftedBy }: Props) => usePageRefusal(reads, liftedBy ?? reads), {
    initialProps: initial,
  })
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['Date'] })
  vi.setSystemTime(1_000)
})

afterEach(() => {
  vi.useRealTimers()
})

describe('usePageRefusal', () => {
  it('refuses the page when any read is refused, and keeps the time for what was under way', () => {
    const { result } = render({ reads: [read(900), refusedAt(950)] })
    expect(result.current.denied).toBe(true)
    expect(result.current.lastRefusal).toBe(950)
    expect(result.current.deniedAt.current).toBe(950)
  })

  it('does not count a read that succeeded in the same round as the refusal, before or after it', () => {
    const hook = render({ reads: [read(900), refusedAt(950)] })
    // The other read answers after the refusal, still in the first round: no check was started.
    hook.rerender({ reads: [read(960), refusedAt(950)] })
    expect(hook.result.current.denied).toBe(true)
  })

  it('lifts only after a check in which every read succeeds; a failure in it keeps the refusal', () => {
    const hook = render({ reads: [read(900), refusedAt(950)] })
    act(() => {
      hook.result.current.check()
    })
    // The refused read now succeeds, the other fails for another reason: not enough.
    hook.rerender({ reads: [failedAt(1_010, 900), read(1_010)] })
    expect(hook.result.current.denied).toBe(true)
    hook.rerender({ reads: [read(1_020), read(1_010)] })
    expect(hook.result.current.denied).toBe(false)
    // The refusal is still remembered for writes that were under way across it.
    expect(hook.result.current.lastRefusal).toBe(950)
  })

  it('a refusal arriving after the check started keeps the page refused', () => {
    const hook = render({ reads: [read(900), refusedAt(950)] })
    act(() => {
      hook.result.current.check()
    })
    hook.rerender({ reads: [read(1_010), refusedAt(1_020)] })
    expect(hook.result.current.denied).toBe(true)
    expect(hook.result.current.lastRefusal).toBe(1_020)
  })

  it('lifts on the reads it is told to, ignoring others that fail for other reasons', () => {
    const list = read(900)
    const hook = render({ reads: [list, refusedAt(950)], liftedBy: [list] })
    act(() => {
      hook.result.current.check()
    })
    const fresh = read(1_010)
    hook.rerender({ reads: [fresh, failedAt(1_010)], liftedBy: [fresh] })
    expect(hook.result.current.denied).toBe(false)
  })

  it('an old refusal left on a read that is no longer asked does not refuse the page again once lifted', () => {
    const list = read(900)
    // The candidates were refused, then their view was left: that read is off and keeps its error.
    const stale = refusedAt(950)
    const hook = render({ reads: [list, stale], liftedBy: [list] })
    act(() => {
      hook.result.current.check()
    })
    const fresh = read(1_010)
    hook.rerender({ reads: [fresh, stale], liftedBy: [fresh] })
    expect(hook.result.current.denied).toBe(false)
    hook.rerender({ reads: [fresh, stale], liftedBy: [fresh] })
    expect(hook.result.current.denied).toBe(false)
    // A new refusal of that read still refuses the page.
    hook.rerender({ reads: [fresh, refusedAt(1_030)], liftedBy: [fresh] })
    expect(hook.result.current.denied).toBe(true)
  })

  it('a check while not refused does nothing', () => {
    const hook = render({ reads: [read(900)] })
    act(() => {
      hook.result.current.check()
    })
    expect(hook.result.current).toMatchObject({ denied: false, lastRefusal: undefined })
  })
})
