import { createContext, use, useEffect, useEffectEvent, useSyncExternalStore } from 'react'

import type { RealtimeHub, RealtimeStatus } from './hub'

const RealtimeContext = createContext<RealtimeHub | undefined>(undefined)

/** Makes `value` the hub of everything below it; the workspace shell, which owns the link, provides it. */
export const RealtimeProvider = RealtimeContext

/** The hub provided by the workspace shell. */
export function useRealtimeHub(): RealtimeHub {
  const hub = use(RealtimeContext)
  if (hub === undefined) throw new Error('useRealtimeHub needs a RealtimeProvider (the workspace shell) above it.')
  return hub
}

/**
 * Whether the link is up, re-rendering only when that changes: not with every message, as
 * `useRealtimeStatus` does through the last message's time. Pages that only switch their polling use this.
 */
export function useRealtimeLive(hub: RealtimeHub): boolean {
  return useSyncExternalStore(hub.onChange, () => hub.status() === 'live')
}

/** The link's state and when the last message came, re-rendering when either changes. */
export function useRealtimeStatus(hub: RealtimeHub): { status: RealtimeStatus; lastMessageAt: number | undefined } {
  const status = useSyncExternalStore(hub.onChange, hub.status)
  const lastMessageAt = useSyncExternalStore(hub.onChange, hub.lastMessageAt)
  return { status, lastMessageAt }
}

/**
 * Subscribes while the component is mounted and `destination` is set; the hub counts subscribers, so
 * the broker subscription ends with the last one. The latest `onMessage` is always the one called.
 */
export function useRealtimeTopic(
  hub: RealtimeHub,
  destination: string | undefined,
  onMessage: (message: unknown) => void,
): void {
  const handle = useEffectEvent(onMessage)
  useEffect(() => {
    if (destination === undefined) return undefined
    return hub.subscribe(destination, (message) => {
      handle(message)
    })
  }, [hub, destination])
}
