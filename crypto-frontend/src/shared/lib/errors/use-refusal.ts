import { useState } from 'react'

import { isAccessDenied } from './api-error'

/** The parts of a query's state a refusal is read from. */
interface ReadState {
  isError: boolean
  error: unknown
  errorUpdatedAt: number
  dataUpdatedAt: number
}

/**
 * Whether the account was refused this read and no read has succeeded since. A refusal outlasts
 * later failures of other kinds (a timeout says nothing about the account), so a page does not
 * show "retry" for what the account may not see; only a successful read lifts it.
 */
export function useRefusal(read: ReadState): boolean {
  const [refusedAt, setRefusedAt] = useState<number | undefined>(undefined)
  const refusedNow = read.isError && isAccessDenied(read.error)
  if (refusedNow && refusedAt !== read.errorUpdatedAt) setRefusedAt(read.errorUpdatedAt)
  if (!refusedNow && refusedAt !== undefined && read.dataUpdatedAt > refusedAt) setRefusedAt(undefined)
  return refusedNow || (refusedAt !== undefined && read.dataUpdatedAt <= refusedAt)
}
