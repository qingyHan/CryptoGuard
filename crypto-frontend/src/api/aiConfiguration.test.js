import { describe, expect, it, vi } from 'vitest'
import { getAiConfiguration, parseAiConfiguration } from './aiConfiguration'
import request from '@/utils/request'
vi.mock('@/utils/request', () => ({ default: vi.fn() }))

const valid = () => ({
  configurationSource: 'PROCESS_SETTINGS',
  connectivity: 'NOT_TESTED',
  evidenceValidation: 'NOT_TESTED',
  forcedOff: true,
  canAttemptLlm: false,
  timeoutSeconds: 30,
  maxRetries: 0,
  providers: ['primary', 'secondary'].map((slot) => ({
    slot,
    hasEndpoint: true,
    hasModel: true,
    hasKey: true,
    configured: true
  }))
})
describe('AI configuration contract', () => {
  it('preserves forced disable and strips unknown secret fields', () => {
    const raw = valid()
    raw.apiKey = 'must-not-reach-view'
    raw.providers[0].endpoint = 'must-not-reach-view'
    const result = parseAiConfiguration(raw)
    expect(result.canAttemptLlm).toBe(false)
    expect(JSON.stringify(result)).not.toContain('must-not-reach-view')
  })
  it.each([
    (raw) => {
      raw.canAttemptLlm = true
    },
    (raw) => {
      raw.providers[0].hasKey = 'false'
    },
    (raw) => {
      raw.providers[0].configured = false
    },
    (raw) => {
      raw.connectivity = 'HEALTHY'
    },
    (raw) => {
      raw.timeoutSeconds = 0
    },
    (raw) => {
      raw.maxRetries = 11
    },
    (raw) => {
      raw.providers = []
    }
  ])('rejects invalid or contradictory state', (mutate) => {
    const raw = valid()
    mutate(raw)
    expect(() => parseAiConfiguration(raw)).toThrow()
  })
  it('uses read-only admin endpoint with inline errors', async () => {
    request.mockResolvedValueOnce(valid())
    await getAiConfiguration()
    expect(request).toHaveBeenCalledWith({
      url: '/admin/settings/ai',
      method: 'get',
      errorFeedback: 'inline'
    })
  })
})
