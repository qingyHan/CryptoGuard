import { describe, expect, it } from 'vitest'

import { chatTraceIdOf, commandOf, utcSecondText } from '@/domains/cognition/model/session'
import type { AgentReply } from '@/domains/cognition'

const reply = (overrides: Partial<AgentReply> = {}): AgentReply => ({
  answer: '结论',
  sessionId: undefined,
  correlationId: undefined,
  messageId: undefined,
  createdAt: undefined,
  grounded: undefined,
  evidenceCount: undefined,
  templateFallback: undefined,
  fallbackReason: undefined,
  dataMissingReason: undefined,
  truncated: false,
  steps: [],
  view: undefined,
  ...overrides,
})

describe('the local commands', () => {
  it('reads /rule and /replay, and leaves anything else to the investigation', () => {
    expect(commandOf('  /rule 放量上涨 ')).toEqual({ kind: 'rule', text: '放量上涨' })
    expect(commandOf('/replay 0xabc')).toEqual({ kind: 'replay', txHash: '0xabc', at: undefined })
    expect(commandOf('/replay 0xabc 2026-10-21T11:35:20')).toEqual({
      kind: 'replay',
      txHash: '0xabc',
      at: new Date(2026, 9, 21, 11, 35, 20).getTime(),
    })
    expect(commandOf('请解释 /rule 的用法')).toBeUndefined()
  })

  it('explains a command that cannot be sent', () => {
    expect(commandOf('/rule   ')?.kind).toBe('invalid')
    expect(commandOf(`/rule ${'x'.repeat(4_001)}`)).toEqual({ kind: 'invalid', reason: '规则最多 4000 个字符' })
    expect(commandOf('/replay')?.kind).toBe('invalid')
    expect(commandOf(`/replay ${'a'.repeat(257)}`)).toEqual({ kind: 'invalid', reason: '交易哈希过长' })
    expect(commandOf('/replay 0xabc 21/10/2026')?.kind).toBe('invalid')
  })

  it('writes a moment as UTC wall-clock text to the second', () => {
    expect(utcSecondText(Date.parse('2026-10-21T03:35:20.900Z'))).toBe('2026-10-21 03:35:20')
  })

  it('names an answer’s decision trace by session and message, safely, with fallbacks', () => {
    expect(chatTraceIdOf(reply({ sessionId: 'session-a', messageId: 'm 1/2' }), 5)).toBe('agent:session-a:m_1_2')
    expect(chatTraceIdOf(reply(), 5)).toBe('agent:session-unknown:message-5')
  })
})
