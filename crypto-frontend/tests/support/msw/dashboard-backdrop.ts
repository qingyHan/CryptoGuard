import { http, HttpResponse } from 'msw'

import { isTotalRead } from '../fixtures/alert-totals'
import { answerTotal } from './alert-totals'
import { respondWith } from './samples'

/**
 * The monitoring and alert reads of the dashboard (the shell's status summary reads the first two, and
 * the pulse strip the unread count, on every workspace page), and the alerts workspace's list and pair
 * choices, answered by default so a test that only lands on a page need not list them. A test about a
 * page registers its own answers with `server.use(...)`, which take precedence.
 */
export const dashboardBackdrop = [
  http.get('/api/monitor/overview', () => respondWith('monitor/overview.ok')),
  http.get('/api/monitor/latency', () => respondWith('monitor/latency.ok')),
  http.get('/api/monitor/sources', () => respondWith('monitor/sources.healthy')),
  http.get('/api/monitor/dq', () => respondWith('monitor/dq.ok')),
  http.get('/api/monitor/dq/incident', () => respondWith('monitor/incident.pass')),
  http.get('/api/monitor/dq/remediation', () => respondWith('monitor/remediation.none')),
  http.get('/api/monitor/dq/trend', () => respondWith('monitor/dq-trend.ok')),
  http.get('/api/monitor/sources/trend', () => respondWith('monitor/sources-trend.ok')),
  http.get('/api/alerts/unread/count', () => respondWith('alerts/unread-count.ok')),
  http.get('/api/user/symbols', () => respondWith('user/symbols.ok')),
  // A Why report records how long it was open when it closes, which may be as a test tears it down.
  http.post('/api/cognition/kpi/event', () => HttpResponse.json({ code: 200, message: 'Success', data: null })),
  http.get('/api/alerts', ({ request }) =>
    isTotalRead(new URL(request.url).searchParams) ? answerTotal(request) : respondWith('alerts/latest.ok'),
  ),
]
