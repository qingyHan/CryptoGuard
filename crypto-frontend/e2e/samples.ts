import type { Route } from '@playwright/test'

import { sample, type SampleName } from '../src/testing/fixtures/samples.ts'

/** Answers an intercepted request with a shared sample: `page.route('**\/api/auth/login', (r) => fulfillWith(r, 'auth/login.ok'))`. */
export async function fulfillWith(route: Route, name: SampleName): Promise<void> {
  const { status, headers, body } = sample(name)
  await route.fulfill({ status, contentType: 'application/json', headers: { ...headers }, body: JSON.stringify(body) })
}
