import { useCallback, useSyncExternalStore } from 'react'

import { isQuoteCurrent, type QuoteValidity } from '../model/quote'

// Browsers clamp larger delays to a signed 32-bit integer. Recheck long deadlines at that boundary.
const MAX_TIMEOUT_MS = 2_147_483_647

/** Wake only at the producer's deadline, including when neither polling nor pushes deliver a new value. */
export function useQuoteExpiry<T extends QuoteValidity & { at?: number | undefined }>(
  quote: T | undefined,
): T | undefined {
  const deadline = quote?.availability === 'AVAILABLE' ? quote.validUntil : undefined
  const subscribe = useCallback(
    (notify: () => void): (() => void) => {
      if (deadline === undefined) return () => undefined
      let timer: ReturnType<typeof setTimeout> | undefined
      const schedule = (): void => {
        if (timer !== undefined) clearTimeout(timer)
        const remaining = deadline - Date.now()
        if (remaining > 0) timer = setTimeout(checkTime, Math.min(MAX_TIMEOUT_MS, remaining))
      }
      const checkTime = (): void => {
        schedule()
        notify()
      }
      // A suspended tab may resume after its deadline or after a wall-clock adjustment.
      const onVisibility = (): void => {
        if (document.visibilityState === 'visible') checkTime()
      }
      schedule()
      document.addEventListener('visibilitychange', onVisibility)
      return () => {
        if (timer !== undefined) clearTimeout(timer)
        document.removeEventListener('visibilitychange', onVisibility)
      }
    },
    [deadline],
  )
  // Read the clock at every snapshot check: a late first update must not use an old render's time.
  const getSnapshot = useCallback(() => quote !== undefined && isQuoteCurrent(quote, Date.now()), [quote])
  const current = useSyncExternalStore(subscribe, getSnapshot)
  return quote?.availability === 'AVAILABLE' && !current ? { ...quote, availability: 'UNAVAILABLE' } : quote
}
