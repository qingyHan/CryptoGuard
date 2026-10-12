import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.fn()
vi.mock('@/utils/request', () => ({
  default: request,
  ensureAccessToken: vi.fn().mockResolvedValue(true),
  getAccessToken: () => 'test-token'
}))
vi.mock('@/utils/devLog', () => ({ devWarn: vi.fn() }))

describe('cognition HTTP API contracts', () => {
  beforeEach(() => request.mockReset())

  it('uses the Why and feedback endpoints without reshaping payloads', async () => {
    request.mockResolvedValue({
      data: { summary: 'why', drivers: [], counterEvidence: [], analogies: [] }
    })
    const api = await import('./cognition')
    const feedback = { alertId: 'a1', decision: 'ACCEPT', evidenceRefs: ['e1'] }
    await api.getWhyAnalysis('a1')
    await api.submitFeedback(feedback)
    expect(request).toHaveBeenNthCalledWith(1, { url: '/cognition/why/a1', method: 'get' })
    expect(request).toHaveBeenNthCalledWith(2, {
      url: '/cognition/feedback',
      method: 'post',
      data: feedback
    })
  })

  it('normalizes snake_case Why metadata for the Vue consumers', async () => {
    request.mockResolvedValue({
      data: {
        summary: 'why',
        drivers: [],
        counter_evidence: [],
        analogies: [],
        execution_path: 'DETERMINISTIC_FALLBACK',
        degraded_reason: 'fallback',
        tokens_in: 1,
        latency_ms: 2
      }
    })
    const { getWhyAnalysis } = await import('./cognition')
    await expect(getWhyAnalysis('a1')).resolves.toMatchObject({
      counterEvidence: [],
      executionPath: 'DETERMINISTIC_FALLBACK',
      degradedReason: 'fallback',
      tokensIn: 1,
      latencyMs: 2
    })
  })

  it('filters empty KPI values while preserving valid numeric zero semantics', async () => {
    request.mockResolvedValue({ data: {} })
    const { getKpiReport } = await import('./cognition')
    await getKpiReport({
      symbol: 'BTC-USDT',
      decisionQualityOutcomeHorizonMinutes: 0,
      decisionQualityLookbackHours: 0,
      decisionQualitySignalSource: 'MODEL',
      decisionQualityStrategyType: 'MACD',
      decisionQualityInterval: '1m',
      decisionQualityAccountId: 'acct-1',
      paperTradingInterval: '1m'
    })
    expect(request).toHaveBeenCalledWith({
      url: '/cognition/kpi',
      method: 'get',
      params: {
        symbol: 'BTC-USDT',
        decisionQualityOutcomeHorizonMinutes: 0,
        decisionQualityLookbackHours: 0,
        decisionQualitySignalSource: 'MODEL',
        decisionQualityStrategyType: 'MACD',
        decisionQualityInterval: '1m',
        decisionQualityAccountId: 'acct-1',
        paperTradingInterval: '1m'
      }
    })
  })

  it('unwraps stored sessions and normalizes stored messages', async () => {
    request
      .mockResolvedValueOnce({ data: [{ sessionId: 's1', symbol: 'BTC-USDT' }] })
      .mockResolvedValueOnce({
        data: [{ messageId: 'm1', sessionId: 's1', role: 'assistant', content: 'ok', steps: [] }]
      })
      .mockResolvedValueOnce({ data: { deleted: true, sessionId: 's1' } })
    const api = await import('./cognition')
    expect(await api.listChatSessions()).toEqual([{ sessionId: 's1', symbol: 'BTC-USDT' }])
    expect(await api.getChatSessionMessages('s1')).toMatchObject([
      { messageId: 'm1', sender: 'agent', content: 'ok' }
    ])
    await api.deleteChatSession('s1')
    expect(request).toHaveBeenNthCalledWith(2, {
      url: '/cognition/chat/sessions/s1/messages',
      method: 'get'
    })
    expect(request).toHaveBeenNthCalledWith(3, {
      url: '/cognition/chat/sessions/s1',
      method: 'delete'
    })
  })

  it('keeps CEP and sandbox operations on their dedicated endpoints', async () => {
    request
      .mockResolvedValueOnce({ data: '{}' })
      .mockResolvedValueOnce({ data: { status: 'NO_MATCH', matchedTimes: [] } })
      .mockResolvedValueOnce({
        data: {
          symbol: 'ETH-USDT',
          targetTime: '2026-01-01 00:00:00',
          timestamps: [],
          realPrices: [],
          counterfactualPrices: [],
          realRsi: [],
          counterfactualRsi: [],
          narrative: 'ok',
          causalClaim: false
        }
      })
    const api = await import('./cognition')
    const signal = new AbortController().signal
    await api.compileCepRule({ symbol: 'ETH-USDT', rule: 'volume spike' }, signal)
    await api.dryRunCepRule({ compiledRuleJson: '{}' }, signal)
    await api.replaySandbox(
      { symbol: 'ETH-USDT', targetTime: '2026-01-01 00:00:00', excludeWhaleTxHash: '0x1' },
      signal
    )
    expect(request).toHaveBeenNthCalledWith(
      1,
      expect.objectContaining({ url: '/cognition/cep/compile', method: 'post', signal })
    )
    expect(request).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({ url: '/cognition/cep/dryrun', method: 'post', signal })
    )
    expect(request).toHaveBeenNthCalledWith(
      3,
      expect.objectContaining({ url: '/cognition/sandbox/replay', method: 'post', signal })
    )
  })

  it.each([
    ['compileCepRule', { rule: '' }],
    ['compileCepRule', { rule: 'x'.repeat(4001) }],
    ['compileCepRule', { symbol: 'x'.repeat(65), rule: 'rule' }],
    ['dryRunCepRule', { compiledRuleJson: {} }],
    ['dryRunCepRule', { compiledRuleJson: 'x'.repeat(64001) }],
    ['replaySandbox', { symbol: 'BTC', targetTime: 1, excludeWhaleTxHash: 'hash' }],
    ['replaySandbox', { symbol: 'BTC', targetTime: 'x'.repeat(65), excludeWhaleTxHash: 'hash' }]
  ])('rejects invalid %s input before transport', async (operation, input) => {
    const api = await import('./cognition')
    await expect(api[operation](input)).rejects.toThrow('请求参数无效')
    expect(request).not.toHaveBeenCalled()
  })

  it('preserves the server default symbol for compilation', async () => {
    request.mockResolvedValue({ code: 200, data: '{}' })
    const { compileCepRule } = await import('./cognition')
    await expect(compileCepRule({ rule: 'rule' })).resolves.toBe('{}')
  })

  it.each([
    ['compileCepRule', { rule: 'rule' }, { code: 403, data: '{}' }],
    ['compileCepRule', { rule: 'rule' }, { data: '' }],
    ['dryRunCepRule', { compiledRuleJson: '{}' }, { data: { status: 'OK', matchedTimes: [1] } }],
    [
      'replaySandbox',
      { symbol: 'BTC', targetTime: '2026-01-01', excludeWhaleTxHash: 'hash' },
      { data: {} }
    ]
  ])('rejects invalid %s responses', async (operation, input, response) => {
    request.mockResolvedValue(response)
    const api = await import('./cognition')
    await expect(api[operation](input)).rejects.toThrow('响应格式无效')
  })

  it.each([
    ['会话列表响应格式无效', { data: { sessions: [] } }, 'listChatSessions'],
    ['会话消息响应格式无效', { data: { messages: [] } }, 'getChatSessionMessages']
  ])(
    'rejects malformed %s instead of leaking a runtime shape error',
    async (message, response, operation) => {
      request.mockResolvedValueOnce(response)
      const api = await import('./cognition')
      const call =
        operation === 'listChatSessions' ? api.listChatSessions() : api.getChatSessionMessages('s1')
      await expect(call).rejects.toThrow(message)
    }
  )
})
