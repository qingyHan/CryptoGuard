import { endpoint } from '@/shared/lib/http'

/** Investigation endpoints (backend CognitionController, served by the cognition sidecar). */
export const cognitionEndpoints = {
  /** One turn of the investigation as server-sent events. */
  chatStream: endpoint('POST', '/cognition/chat/stream'),
  /** The same turn answered as one JSON reply: only when the stream could not start. */
  chat: endpoint('POST', '/cognition/chat'),
}
