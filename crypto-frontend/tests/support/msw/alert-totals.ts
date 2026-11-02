import { HttpResponse } from 'msw'

import { BACKLOG, totalPageBody, type AlertTotals } from '../fixtures/alert-totals'

/** The backend's answer to a total read of `/api/alerts` (`size=1`) under `totals`. */
export function answerTotal(request: Request, totals: AlertTotals = BACKLOG): Response {
  return HttpResponse.json(totalPageBody(new URL(request.url).searchParams, totals))
}
