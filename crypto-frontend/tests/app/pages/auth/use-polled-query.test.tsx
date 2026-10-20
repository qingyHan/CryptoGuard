import { QueryClientProvider, queryOptions } from '@tanstack/react-query'
import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { createQueryClient } from '@/app/query-client'
import { usePolledQuery } from '@/pages/auth/use-polled-query'

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
})
afterEach(() => {
  vi.useRealTimers()
})

/** A query whose answers are taken in turn from `answers`; an Error is thrown as a failed read. */
function scripted(answers: (number | Error)[], refetchInterval: number | false = 5_000) {
  const calls = { count: 0 }
  const options = queryOptions({
    queryKey: ['polled', 'example'],
    refetchInterval,
    queryFn: async () => {
      const answer = answers[Math.min(calls.count, answers.length - 1)]
      calls.count += 1
      if (answer instanceof Error || answer === undefined) throw answer ?? new Error('no answer')
      return answer
    },
  })
  return { options, calls }
}

function renderPolled(options: ReturnType<typeof scripted>['options']) {
  const client = createQueryClient()
  return renderHook(() => usePolledQuery(options), {
    wrapper: ({ children }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>,
  })
}

describe('usePolledQuery', () => {
  it('reads at once and again every interval, following the newest answer', async () => {
    const { options, calls } = scripted([1, 2])
    const { result } = renderPolled(options)

    await vi.waitFor(() => {
      expect(result.current).toEqual({ data: 1, failed: false })
    })
    act(() => {
      vi.advanceTimersByTime(5_000)
    })
    await vi.waitFor(() => {
      expect(result.current.data).toBe(2)
    })
    expect(calls.count).toBe(2)
  })

  it('reports a failure only while there is nothing to show, and recovers on a later read', async () => {
    const { options } = scripted([new Error('down'), 3, new Error('down again')])
    const { result } = renderPolled(options)

    await vi.waitFor(() => {
      expect(result.current).toEqual({ data: undefined, failed: true })
    })
    act(() => {
      vi.advanceTimersByTime(5_000)
    })
    await vi.waitFor(() => {
      expect(result.current).toEqual({ data: 3, failed: false })
    })
    act(() => {
      vi.advanceTimersByTime(5_000)
    })
    // A failed read keeps the last answer on screen.
    await vi.waitFor(() => {
      expect(result.current).toEqual({ data: 3, failed: false })
    })
  })

  it('reads once when the query has no interval', async () => {
    const { options, calls } = scripted([1, 2], false)
    const { result } = renderPolled(options)
    await vi.waitFor(() => {
      expect(result.current.data).toBe(1)
    })

    act(() => {
      vi.advanceTimersByTime(60_000)
    })

    expect(calls.count).toBe(1)
  })

  it('stops reading once unmounted', async () => {
    const { options, calls } = scripted([1])
    const { result, unmount } = renderPolled(options)
    await vi.waitFor(() => {
      expect(result.current.data).toBe(1)
    })

    unmount()
    act(() => {
      vi.advanceTimersByTime(20_000)
    })

    expect(calls.count).toBe(1)
  })
})
