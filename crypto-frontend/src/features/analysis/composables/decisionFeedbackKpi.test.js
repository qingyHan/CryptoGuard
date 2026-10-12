import { describe, expect, it } from 'vitest'
import {
  applyDecisionFeedbackKpiPayload,
  createDecisionFeedbackKpiState
} from './decisionFeedbackKpi'

describe('decisionFeedbackKpi', () => {
  it('creates independent defaults for every consumer', () => {
    const first = createDecisionFeedbackKpiState()
    const second = createDecisionFeedbackKpiState()
    first.decisionQualitySourceBreakdown.push({ decisionSource: 'MODEL_SIGNAL' })
    expect(second.decisionQualitySourceBreakdown).toEqual([])
    expect(second.decisionQualityMinSuggestionCount).toBe(30)
  })

  it('normalizes wrapped payloads, legacy unsure aliases and source rows', () => {
    const target = createDecisionFeedbackKpiState()
    applyDecisionFeedbackKpiPayload(target, {
      data: {
        totalDecisions: '4',
        holdCount: 2,
        decisionQualityMaxSyntheticOutcomeRate: 0,
        decisionQualitySourceBreakdown: [
          { decisionSource: 'AGENT_CHAT', suggestionCount: '3', outcomeLinkedRate: '0.5' }
        ]
      }
    })

    expect(target.totalDecisions).toBe(4)
    expect(target.unsureCount).toBe(2)
    expect(target.decisionQualityMaxSyntheticOutcomeRate).toBe(0)
    expect(target.decisionQualitySourceBreakdown[0]).toMatchObject({
      decisionSource: 'AGENT_CHAT',
      suggestionCount: 3,
      outcomeLinkedRate: 0.5,
      readinessStatus: 'INSUFFICIENT_SAMPLE'
    })
  })

  it('resets missing fields when a newer payload is sparse', () => {
    const target = createDecisionFeedbackKpiState()
    applyDecisionFeedbackKpiPayload(target, { totalDecisions: 9, paperTradingSignalCount: 5 })
    applyDecisionFeedbackKpiPayload(target, { totalDecisions: 1 })
    expect(target.totalDecisions).toBe(1)
    expect(target.paperTradingSignalCount).toBe(0)
  })

  it.each([true, false, [], {}, Infinity, NaN, 'not-a-number'])(
    'rejects non-finite or non-numeric KPI values: %j',
    (value) => {
      const target = createDecisionFeedbackKpiState()
      applyDecisionFeedbackKpiPayload(target, {
        totalDecisions: value,
        decisionQualitySourceBreakdown: [{ suggestionCount: value }]
      })
      expect(target.totalDecisions).toBe(0)
      expect(target.decisionQualitySourceBreakdown[0].suggestionCount).toBe(0)
    }
  )
})
