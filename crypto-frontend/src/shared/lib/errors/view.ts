import { useRefusal } from './use-refusal'
import { isAccessDenied } from './api-error'

/**
 * A read as a page shows it: data the account may not read is dropped rather than kept on screen, and
 * a failed refresh keeps what an earlier read brought.
 */
export interface View<T> {
  data: T | undefined
  /** The latest read failed; `data`, when present, is from an earlier one. */
  failed: boolean
  /** The account may not read it. */
  denied: boolean
}

export function viewOf<T>(read: { data: T | undefined; isError: boolean; error: unknown }): View<T> {
  const denied = read.isError && isAccessDenied(read.error)
  return { data: denied ? undefined : read.data, failed: read.isError, denied }
}

/**
 * `viewOf` for a component that keeps the read on screen: a refusal outlasts later failures of other
 * kinds, so what was read before it stays hidden until a read succeeds again.
 */
export function useView<T>(read: {
  data: T | undefined
  isError: boolean
  error: unknown
  errorUpdatedAt: number
  dataUpdatedAt: number
}): View<T> {
  const denied = useRefusal(read)
  return { data: denied ? undefined : read.data, failed: read.isError, denied }
}
