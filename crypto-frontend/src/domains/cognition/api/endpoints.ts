import { endpoint } from '@/shared/lib/http'

/** Investigation endpoints (backend CognitionController, served by the cognition sidecar). */
export const cognitionEndpoints = {
  /** One turn of the investigation as server-sent events. */
  chatStream: endpoint('POST', '/cognition/chat/stream'),
  /** The same turn answered as one JSON reply: only when the stream could not start. */
  chat: endpoint('POST', '/cognition/chat'),
  /** The reader's saved conversations, newest first. */
  sessions: endpoint('GET', '/cognition/chat/sessions'),
  /** One saved conversation's messages, with the full steps of every answer. */
  sessionMessages: endpoint('GET', '/cognition/chat/sessions/{sessionId}/messages'),
  /** Deletes a saved conversation; refused while a turn of it runs. */
  deleteSession: endpoint('DELETE', '/cognition/chat/sessions/{sessionId}'),
  /** A rule in words compiled into a CEP rule (JSON text). */
  cepCompile: endpoint('POST', '/cognition/cep/compile'),
  /** A compiled rule tried on the recent candles the backend can read; nothing is deployed. */
  cepDryRun: endpoint('POST', '/cognition/cep/dryrun'),
  /** How price and RSI would have moved without one whale trade (a sensitivity, not a causal estimate). */
  sandboxReplay: endpoint('POST', '/cognition/sandbox/replay'),
  /** The Why engine's report on one alert, by record id (or business id). */
  why: endpoint('GET', '/cognition/why/{alertId}'),
  /** The reader's verdict on a report. */
  feedback: endpoint('POST', '/cognition/feedback'),
  /** One usage event for the decision-quality KPIs. */
  kpiEvent: endpoint('POST', '/cognition/kpi/event'),
}
