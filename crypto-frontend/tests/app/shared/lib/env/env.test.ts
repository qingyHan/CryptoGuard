import { afterEach, describe, expect, it, vi } from 'vitest'

/** The configuration as read by a page built with the environment stubbed now. */
async function configuration(): Promise<{ errorReportingUrl: string | undefined }> {
  vi.resetModules()
  return import('@/shared/lib/env')
}

afterEach(() => {
  vi.unstubAllEnvs()
})

describe('the build configuration', () => {
  it('names no error reporting address unless the build sets one', async () => {
    vi.stubEnv('VITE_ERROR_REPORTING_URL', undefined)
    expect((await configuration()).errorReportingUrl).toBeUndefined()
    vi.stubEnv('VITE_ERROR_REPORTING_URL', '   ')
    expect((await configuration()).errorReportingUrl).toBeUndefined()
  })

  it('takes the error reporting address the build sets, without surrounding space', async () => {
    vi.stubEnv('VITE_ERROR_REPORTING_URL', '  https://reports.cryptoguard.test/frontend  ')
    expect((await configuration()).errorReportingUrl).toBe('https://reports.cryptoguard.test/frontend')
  })
})
