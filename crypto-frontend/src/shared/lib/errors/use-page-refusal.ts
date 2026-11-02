import { useEffect, useRef, useState, type RefObject } from 'react'

import { isAccessDenied } from './api-error'

/** The parts of a query's state a refusal is read from. */
interface ReadState {
  isError: boolean
  error: unknown
  errorUpdatedAt: number
  dataUpdatedAt: number
}

interface PageRefusal {
  /** The account may not see the page now. */
  denied: boolean
  /** When the page was last refused, kept after the refusal is lifted: what was read or sent before is not trusted. */
  lastRefusal: number | undefined
  /** The same, for code that runs outside rendering (a write awaiting its answer). */
  deniedAt: RefObject<number | undefined>
  /** Marks the start of a check by the reader; call it as the reads are asked again. */
  check: () => void
}

const refusedAt = (read: ReadState): number => (read.isError && isAccessDenied(read.error) ? read.errorUpdatedAt : 0)

/**
 * A page whose reads share one access rule: a refusal of any refuses the page. Only a check the reader
 * starts after the refusal can lift it, and only once every read in `liftedBy` has succeeded in that
 * check and none was refused again. A read that succeeded in the same round as the refusal, before or
 * after it arrived, proves nothing, nor does a later read that failed for another reason.
 */
export function usePageRefusal(reads: readonly ReadState[], liftedBy: readonly ReadState[] = reads): PageRefusal {
  const [refusal, setRefusal] = useState<number | undefined>(undefined)
  const [checkAt, setCheckAt] = useState<number | undefined>(undefined)
  // Refusals up to here were lifted. A read that is not asked again (one that is off while its view is
  // not shown) keeps its old refusal; it must not refuse the page anew.
  const [clearedThrough, setClearedThrough] = useState(0)
  const latest = Math.max(0, ...reads.map(refusedAt).filter((at) => at > clearedThrough))
  if (latest > 0 && (refusal === undefined || latest > refusal)) setRefusal(latest)
  const lifted =
    refusal !== undefined &&
    checkAt !== undefined &&
    checkAt > refusal &&
    latest <= refusal &&
    liftedBy.every((read) => !read.isError && read.dataUpdatedAt >= checkAt)
  if (lifted) {
    setRefusal(undefined)
    setCheckAt(undefined)
    setClearedThrough(refusal)
  }
  const [lastRefusal, setLastRefusal] = useState<number | undefined>(undefined)
  if (refusal !== undefined && refusal !== lastRefusal) setLastRefusal(refusal)
  const deniedAt = useRef<number | undefined>(undefined)
  useEffect(() => {
    deniedAt.current = lastRefusal
  }, [lastRefusal])
  return {
    denied: refusal !== undefined && !lifted,
    lastRefusal,
    deniedAt,
    check: () => {
      if (refusal !== undefined) setCheckAt(Date.now())
    },
  }
}
