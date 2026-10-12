import { describe, expect, it } from 'vitest'
import { normalizeAgentResponse, normalizeStoredMessage } from './cognitionMessageAdapter'

describe('cognition message adapter', () => {
  describe.each([
    ['agent', normalizeAgentResponse],
    ['stored', normalizeStoredMessage]
  ])('%s response boundary', (_name, normalize) => {
    it.each([
      [null, 'object_required'],
      [[], 'object_required'],
      ['message', 'object_required'],
      [{ steps: {} }, 'steps'],
      [{ steps: [null] }, 'step'],
      [{ steps: [{ latencyMs: 'fast' }] }, 'latencyMs'],
      [{ content: {} }, 'content'],
      [{ grounded: 'false' }, 'grounded'],
      [{ isTemplateFallback: 'true' }, 'isTemplateFallback'],
      [{ evidenceCount: Infinity }, 'evidenceCount'],
      [{ evidenceCount: -1 }, 'evidenceCount'],
      [{ evidenceCount: 1.5 }, 'evidenceCount'],
      [{ viewSpec: [] }, 'viewSpec']
    ])('rejects malformed known fields: %j', (payload, field) => {
      expect(() => normalize(payload)).toThrow(`invalid_cognition_message:${field}`)
    })

    it('accepts nullable optional fields and does not mutate the input', () => {
      const payload = Object.freeze({
        steps: null,
        sessionId: null,
        viewSpec: null,
        grounded: null
      })
      expect(normalize(payload)).toMatchObject({
        steps: [],
        sessionId: undefined,
        viewSpec: null,
        grounded: undefined,
        evidenceCount: undefined
      })
      expect(payload.steps).toBeNull()
    })
  })
  it('normalizes an agent response and structured step input', () => {
    const result = normalizeAgentResponse({
      sessionId: 's1',
      answer: '结论',
      steps: [{ stepIndex: 2, actionName: 'query', actionInput: { symbol: 'BTC' } }]
    })
    expect(result).toMatchObject({
      sessionId: 's1',
      sender: 'agent',
      content: '结论',
      steps: [{ stepNumber: 2, action: 'query', actionInput: '{"symbol":"BTC"}' }]
    })
  })

  it('normalizes stored assistant messages', () => {
    expect(
      normalizeStoredMessage({
        messageId: 'm1',
        sessionId: 's1',
        role: 'assistant',
        content: '历史消息',
        steps: []
      })
    ).toMatchObject({ messageId: 'm1', sender: 'agent', content: '历史消息', steps: [] })
  })

  it.each([true, false, null, undefined])(
    'preserves historical fallback qualification: %s',
    (flag) => {
      const result = normalizeStoredMessage({
        role: 'assistant',
        content: '原回答',
        isTemplateFallback: flag,
        fallbackReason: flag === true ? 'llm_unavailable' : null
      })
      expect(result.isTemplateFallback).toBe(flag ?? undefined)
      expect(result.fallbackReason).toBe(flag === true ? 'llm_unavailable' : null)
    }
  )
})
