/** The Why report, the reader's verdict on it, and the usage events it records. */
import type { HttpClient } from '@/shared/lib/http'

import type { FeedbackBody, KpiEvent } from '../model/audit'
import type { WhyReport } from '../model/why'
import { whyReportOf } from './dto'
import { cognitionEndpoints } from './endpoints'

/** The report takes the engine a while: tools first, then the model. */
const WHY_TIMEOUT_MS = 60_000
/** The backend refuses an event whose extra is longer (KpiEventRequest). */
const EXTRA_LIMIT = 16_384

const answered = (data: unknown): undefined => {
  if (data !== null && data !== undefined) throw new TypeError('The write answered with unexpected data.')
  return undefined
}

export function fetchWhyReport(http: HttpClient, recordId: number, signal: AbortSignal): Promise<WhyReport> {
  return http.send(cognitionEndpoints.why, {
    params: { alertId: recordId },
    signal,
    timeoutMs: WHY_TIMEOUT_MS,
    parse: whyReportOf,
  })
}

export function submitFeedback(http: HttpClient, body: FeedbackBody): Promise<undefined> {
  return http.send(cognitionEndpoints.feedback, { body, parse: answered })
}

/** Records a usage event. A failure is dropped: counting must never get in the reader's way. */
export async function recordKpiEvent(http: HttpClient, event: KpiEvent): Promise<void> {
  const extra = JSON.stringify(event.extra)
  try {
    await http.send(cognitionEndpoints.kpiEvent, {
      body: {
        eventType: event.eventType,
        alertId: event.alertId,
        symbol: event.symbol,
        latencyMs: event.latencyMs,
        clientTs: event.clientTs,
        extra: extra.length <= EXTRA_LIMIT ? extra : '{}',
      },
      parse: answered,
    })
  } catch {
    // Dropped on purpose (see above).
  }
}
