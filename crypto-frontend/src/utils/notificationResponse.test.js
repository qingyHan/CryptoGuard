import { describe, expect, it } from 'vitest'
import { unwrapNotificationResponse, isNotificationPermissionError } from './notificationResponse'

describe('notification response boundary', () => {
  it('preserves legacy payloads and unwraps success including null', () => {
    const data = { summary: {} }
    expect(unwrapNotificationResponse(data)).toBe(data)
    expect(unwrapNotificationResponse({ code: 200, data })).toBe(data)
    expect(unwrapNotificationResponse({ code: 200, data: null })).toBeNull()
  })
  it.each([401, 403, 204, 500])('rejects business code %s before treating it as data', (code) => {
    expect(() => unwrapNotificationResponse({ code, data: null })).toThrow('未成功')
  })
  it.each([null, undefined, [], 'invalid', 0])('rejects malformed response %j', (value) => {
    expect(() => unwrapNotificationResponse(value)).toThrow('格式无效')
  })
  it('distinguishes permission failures from retryable availability failures', () => {
    for (const status of [401, 403]) {
      expect(isNotificationPermissionError({ status })).toBe(true)
      expect(isNotificationPermissionError({ response: { status } })).toBe(true)
    }
    expect(isNotificationPermissionError({ status: 500 })).toBe(false)
    expect(isNotificationPermissionError(null)).toBe(false)
    expect(isNotificationPermissionError(new Error('network failed'))).toBe(false)
  })
})
