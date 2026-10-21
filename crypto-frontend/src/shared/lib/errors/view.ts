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
