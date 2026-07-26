import { beforeEach, describe, expect, it, vi } from 'vitest'
import { readFile } from 'node:fs/promises'

const requestMock = vi.hoisted(() => vi.fn())
const devLog = vi.hoisted(() => ({
  devWarn: vi.fn()
}))

vi.mock('@/utils/request', () => ({
  default: requestMock
}))

vi.mock('@/utils/devLog', () => devLog)

describe('cognition api', () => {
  beforeEach(() => {
    requestMock.mockReset()
    devLog.devWarn.mockReset()
  })

  it('tracks KPI events with client timestamp and JSON string extra normalized', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'alert_action',
      alertId: 42,
      symbol: 'BTC-USDT',
      latencyMs: 120,
      extra: { action: 'ACCEPT' }
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi/event',
      method: 'post',
      data: expect.objectContaining({
        eventType: 'alert_action',
        alertId: 42,
        symbol: 'BTC-USDT',
        latencyMs: 120,
        extra: JSON.stringify({ action: 'ACCEPT' }),
        clientTs: expect.any(Number)
      })
    })
  })

  it('keeps valid JSON object string KPI extra unchanged', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'agent_chat_response',
      alertId: 'agent:session-1:message-1',
      extra: '{"grounded":true}'
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi/event',
      method: 'post',
      data: expect.objectContaining({
        extra: '{"grounded":true}'
      })
    })
  })

  it('falls back to empty JSON object for non-object KPI extra payloads', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'paper_trading_signal',
      alertId: 'paper:account-1:BTC-USDT:1m',
      extra: [{ signal: 'BUY' }]
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi/event',
      method: 'post',
      data: expect.objectContaining({
        extra: '{}'
      })
    })
  })

  it('routes non-object KPI extra normalization diagnostics without exposing payload', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'paper_trading_signal',
      alertId: 'paper:account-1:BTC-USDT:1m',
      extra: [{ signal: 'BUY', secretPayload: 'must-not-log' }]
    })

    expect(devLog.devWarn).toHaveBeenCalledWith('[cognition/kpi/event] normalized extra:', {
      eventType: 'paper_trading_signal',
      reason: 'non_object_json'
    })
    expect(JSON.stringify(devLog.devWarn.mock.calls)).not.toContain('must-not-log')
  })

  it('falls back to empty JSON object for invalid JSON string KPI extra', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'agent_chat_response',
      alertId: 'agent:session-2:message-1',
      extra: '{grounded:true'
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi/event',
      method: 'post',
      data: expect.objectContaining({
        extra: '{}'
      })
    })
  })

  it('routes invalid JSON string KPI extra diagnostics without exposing payload', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'agent_chat_response',
      alertId: 'agent:session-2:message-1',
      extra: '{grounded:true,secretPayload:"must-not-log"}'
    })

    expect(devLog.devWarn).toHaveBeenCalledWith('[cognition/kpi/event] normalized extra:', {
      eventType: 'agent_chat_response',
      reason: 'invalid_json_string'
    })
    expect(JSON.stringify(devLog.devWarn.mock.calls)).not.toContain('must-not-log')
  })

  it('keeps KPI tracking silent when payload is missing', async () => {
    const { trackKpiEvent } = await import('./cognition')

    await expect(trackKpiEvent(null)).resolves.toBeUndefined()

    expect(requestMock).not.toHaveBeenCalled()
  })

  it('keeps KPI tracking silent when event type is blank', async () => {
    const { trackKpiEvent } = await import('./cognition')

    await expect(
      trackKpiEvent({
        eventType: '   ',
        alertId: 'alert-blank'
      })
    ).resolves.toBeUndefined()

    expect(requestMock).not.toHaveBeenCalled()
  })

  it('preserves zero latency KPI measurements', async () => {
    const { trackKpiEvent } = await import('./cognition')
    requestMock.mockResolvedValue({})

    await trackKpiEvent({
      eventType: 'alert_view',
      alertId: 'alert-zero-latency',
      latencyMs: 0,
      extra: { interaction: 'DRAWER_OPEN' }
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi/event',
      method: 'post',
      data: expect.objectContaining({
        latencyMs: 0
      })
    })
  })

  it('documents passive alert close as a view-duration event instead of feedback', async () => {
    const source = await readFile('src/api/cognition.js', 'utf8')

    expect(source).toContain('alert_view_duration')
    expect(source).toContain('浏览/离开')
  })

  it('keeps KPI tracking failure silent for the user but routes diagnostics through devWarn', async () => {
    const { trackKpiEvent } = await import('./cognition')
    const error = new Error('network down')
    requestMock.mockRejectedValue(error)

    await expect(
      trackKpiEvent({
        eventType: 'evidence_drilldown',
        alertId: 7
      })
    ).resolves.toBeUndefined()

    expect(devLog.devWarn).toHaveBeenCalledWith(
      '[cognition/kpi/event] track failed:',
      'network down'
    )
  })

  it('fetches KPI report with optional paper trading filters', async () => {
    const { getKpiReport } = await import('./cognition')
    requestMock.mockResolvedValue({ data: {} })

    await getKpiReport({
      symbol: 'BTC-USDT',
      decisionQualityOutcomeHorizonMinutes: 30,
      decisionQualityLookbackHours: 72,
      decisionQualityWindowAnchor: 'OUTCOME_EVALUATED_AT_MS',
      paperTradingFeedMode: 'REALTIME',
      paperTradingSignalSource: 'SYSTEM',
      paperTradingStrategyType: 'MANUAL',
      paperTradingInterval: '1m',
      paperTradingAccountId: 'paper-1234567890'
    })

    expect(requestMock).toHaveBeenCalledWith({
      url: '/cognition/kpi',
      method: 'get',
      params: {
        symbol: 'BTC-USDT',
        decisionQualityOutcomeHorizonMinutes: 30,
        decisionQualityLookbackHours: 72,
        decisionQualityWindowAnchor: 'OUTCOME_EVALUATED_AT_MS',
        paperTradingFeedMode: 'REALTIME',
        paperTradingSignalSource: 'SYSTEM',
        paperTradingStrategyType: 'MANUAL',
        paperTradingInterval: '1m',
        paperTradingAccountId: 'paper-1234567890'
      }
    })
  })

  it('normalizes agent grounding metadata from chat responses', async () => {
    const { sendChatMessage } = await import('./cognition')
    requestMock.mockResolvedValue({
      data: {
        sessionId: 'session-1',
        answer: '基于项目证据的回答',
        grounded: true,
        evidenceCount: 2,
        dataMissingReason: null,
        isTemplateFallback: false,
        fallbackReason: null,
        steps: [
          {
            stepIndex: 0,
            latencyMs: 12,
            thought: '读取项目数据',
            actionName: 'query_kline',
            actionInput: { symbol: 'BTC-USDT' },
            observation: { count: 1 }
          }
        ]
      }
    })

    const result = await sendChatMessage({
      sessionId: '',
      symbol: 'BTC-USDT',
      message: '现在可以买吗'
    })

    expect(result).toMatchObject({
      sessionId: 'session-1',
      sender: 'agent',
      content: '基于项目证据的回答',
      grounded: true,
      evidenceCount: 2,
      dataMissingReason: null
    })
    expect(result.steps[0]).toMatchObject({
      action: 'query_kline',
      observation: '{"count":1}'
    })
  })
})
