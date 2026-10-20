import { http } from 'msw'

import { respondWith } from './samples'

/**
 * The monitoring and alert reads of the dashboard, answered by default so a test that only lands on
 * it (the bare address, a sign-in that goes on to /dashboard) need not list them. A test about the
 * dashboard registers its own answers with `server.use(...)`, which take precedence.
 */
export const dashboardBackdrop = [
  http.get('/api/monitor/overview', () => respondWith('monitor/overview.ok')),
  http.get('/api/monitor/sources', () => respondWith('monitor/sources.healthy')),
  http.get('/api/monitor/dq', () => respondWith('monitor/dq.ok')),
  http.get('/api/monitor/dq/incident', () => respondWith('monitor/incident.pass')),
  http.get('/api/monitor/dq/remediation', () => respondWith('monitor/remediation.none')),
  http.get('/api/monitor/dq/trend', () => respondWith('monitor/dq-trend.ok')),
  http.get('/api/monitor/sources/trend', () => respondWith('monitor/sources-trend.ok')),
  http.get('/api/alerts/statistics', () => respondWith('alerts/statistics.ok')),
  http.get('/api/alerts', () => respondWith('alerts/latest.ok')),
]
