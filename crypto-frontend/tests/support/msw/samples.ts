import { HttpResponse } from 'msw'

import { sample, type SampleName } from '../fixtures/samples'

/** The captured run tags, answered for the run asked about: the capture is of another run id. */
export function runTagsFor(runId: string): HttpResponse<string> {
  const { status, headers, body } = sample('backtests/run-tags')
  if (typeof body !== 'object' || body === null || !('data' in body)) throw new TypeError('No run tags.')
  const { data } = body
  if (typeof data !== 'object' || data === null) throw new TypeError('No run tags.')
  return new HttpResponse(JSON.stringify({ ...body, data: { ...data, runId } }), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  })
}

/** An MSW response carrying a shared sample: `http.post('/api/auth/login', () => respondWith('auth/login.ok'))`. */
export function respondWith(name: SampleName): HttpResponse<string> {
  const { status, headers, body } = sample(name)
  return new HttpResponse(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } })
}
