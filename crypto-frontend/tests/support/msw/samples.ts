import { HttpResponse } from 'msw'

import { sample, type SampleName } from '../fixtures/samples'

/** An MSW response carrying a shared sample: `http.post('/api/auth/login', () => respondWith('auth/login.ok'))`. */
export function respondWith(name: SampleName): HttpResponse<string> {
  const { status, headers, body } = sample(name)
  return new HttpResponse(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } })
}
