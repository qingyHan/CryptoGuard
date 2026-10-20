import { useQueryClient, type QueryExecuteOptions, type QueryKey } from '@tanstack/react-query'
import { useEffect, useEffectEvent, useSyncExternalStore } from 'react'

export interface PolledQuery<T> {
  data: T | undefined
  /** The last attempt failed and there is nothing to show. */
  failed: boolean
}

/**
 * Reads the query described by `options` into the query cache now and then at the query's own
 * `refetchInterval` while mounted, and follows the cached result. It drives the QueryClient directly instead of through `useQuery`: the sign-in scene is
 * the only place outside the workspace that reads server data, and sharing `useQuery`'s observer code
 * with the workspace made the bundler move query code into a chunk every first screen loads.
 * Requests are still deduplicated, cancelled and cached by TanStack Query.
 */
export function usePolledQuery<T, TKey extends QueryKey>(
  options: QueryExecuteOptions<T, Error, T, T, TKey> & { refetchInterval?: unknown },
): PolledQuery<T> {
  const intervalMs = typeof options.refetchInterval === 'number' ? options.refetchInterval : undefined
  const client = useQueryClient()
  const cache = client.getQueryCache()
  const query = cache.build(client, options)

  const state = useSyncExternalStore(
    (onChange) =>
      cache.subscribe((event) => {
        if (event.query.queryHash === query.queryHash) onChange()
      }),
    () => query.state,
  )

  // A failure is kept in the query's state, where `failed` reads it. A tick for a key that is no
  // longer current is skipped.
  const ask = useEffectEvent((forHash: string) => {
    if (forHash !== query.queryHash) return
    const { refetchInterval: _interval, ...execute } = options
    void client.query({ ...execute, staleTime: 0, retry: false }).catch(() => undefined)
  })
  // The key's hash stands for the key, which is rebuilt on every render.
  const hash = query.queryHash
  useEffect(() => {
    ask(hash)
    if (intervalMs === undefined) return undefined
    const timer = setInterval(() => {
      ask(hash)
    }, intervalMs)
    return () => {
      clearInterval(timer)
    }
  }, [hash, intervalMs])

  return { data: state.data, failed: state.status === 'error' && state.data === undefined }
}
