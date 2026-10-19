import { expect, it, vi } from 'vitest'

import type { CloseReason } from '@/shared/lib/realtime/hub'
import { stompConnections } from '@/shared/lib/realtime/stomp-connection'

vi.mock('@stomp/stompjs', () => {
  throw new Error('chunk failed to load')
})

it('reports a dropped link when the STOMP client cannot be loaded, so the hub retries', async () => {
  const onClosed = vi.fn<(reason: CloseReason) => void>()
  stompConnections('ws://x')({}, { onConnected: vi.fn<() => void>(), onClosed })
  await vi.waitFor(() => {
    expect(onClosed).toHaveBeenCalledWith({ kind: 'network' })
  })
})

it('stays silent about a failed load once the connection was closed', async () => {
  const onClosed = vi.fn<(reason: CloseReason) => void>()
  stompConnections('ws://x')({}, { onConnected: vi.fn<() => void>(), onClosed }).close()
  const witness = vi.fn<(reason: CloseReason) => void>()
  stompConnections('ws://x')({}, { onConnected: vi.fn<() => void>(), onClosed: witness })
  await vi.waitFor(() => {
    expect(witness).toHaveBeenCalledOnce()
  })
  expect(onClosed).not.toHaveBeenCalled()
})
