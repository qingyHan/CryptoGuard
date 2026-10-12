import { describe, expect, it } from 'vitest'
import { parseModelAnalysisEnvelope } from './analysis'

describe('model analysis response contract', () => {
  it('unwraps the standard envelope and preserves governance metadata', () => {
    const payload = {
      items: [{ signal: 'BUY' }],
      gate: { status: 'PASS' },
      recommendation: { model: 'v2' }
    }
    expect(parseModelAnalysisEnvelope({ code: 200, data: payload })).toBe(payload)
    expect(parseModelAnalysisEnvelope(payload)).toBe(payload)
  })

  it('accepts a valid empty item list', () => {
    expect(parseModelAnalysisEnvelope({ items: [] })).toEqual({ items: [] })
  })

  it.each([null, undefined, [], {}, { data: null }, { items: null }, { items: {} }])(
    'rejects missing or malformed items: %j',
    (value) => {
      expect(() => parseModelAnalysisEnvelope(value)).toThrow('模型分析响应格式无效')
    }
  )

  it.each([[null], [{}], ['signal'], [false]])('rejects malformed item entries: %j', (items) => {
    expect(() => parseModelAnalysisEnvelope({ items })).toThrow('模型分析响应格式无效')
  })

  it.each([204, 401, 403])('rejects controlled business code %s', (code) => {
    expect(() => parseModelAnalysisEnvelope({ code, data: { items: [] } })).toThrow(
      '模型分析请求未成功'
    )
  })
})
