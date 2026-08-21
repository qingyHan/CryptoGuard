import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import {
  COPILOT_CONTEXT_KIND,
  copilotContextFromQuery,
  copilotContextToQuery,
  normalizeCopilotContext
} from './copilotContext'
import { useCopilotLaunchStore } from './stores/copilotLaunch'

describe('Copilot context contract', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('normalizes closed context kinds, symbols, timestamps, and evidence identifiers', () => {
    const context = normalizeCopilotContext({
      kind: 'alert',
      symbol: 'ethusdt',
      alertId: 42,
      timestamp: '2026-07-30T12:00:00Z',
      evidenceNodeIds: ['depth-1', 'depth-1', 'feature-2']
    })

    expect(context).toEqual({
      kind: COPILOT_CONTEXT_KIND.ALERT,
      symbol: 'ETH-USDT',
      alertId: '42',
      timestamp: Date.parse('2026-07-30T12:00:00Z'),
      evidenceNodeIds: ['depth-1', 'feature-2'],
      sourceRoute: '',
      label: '',
      initialMessage: ''
    })
    expect(Object.isFrozen(context)).toBe(true)
  })

  it('keeps prompts out of URL projections and reconstructs stable route context', () => {
    const query = copilotContextToQuery({
      kind: COPILOT_CONTEXT_KIND.ALERT,
      symbol: 'BTC-USDT',
      alertId: 'alert-7',
      evidenceNodeIds: ['node-1'],
      sourceRoute: '/alerts',
      initialMessage: '敏感的完整告警说明'
    })

    expect(query).toEqual({
      context: 'ALERT',
      symbol: 'BTC-USDT',
      alertId: 'alert-7',
      evidence: 'node-1',
      from: '/alerts'
    })
    expect(JSON.stringify(query)).not.toContain('敏感的完整告警说明')
    expect(copilotContextFromQuery(query)).toMatchObject({
      kind: 'ALERT',
      symbol: 'BTC-USDT',
      alertId: 'alert-7',
      evidenceNodeIds: ['node-1']
    })
  })

  it('consumes rich launch context exactly once while server sessions remain external', () => {
    const store = useCopilotLaunchStore()
    store.prepare({
      kind: 'ALERT',
      symbol: 'SOLUSDT',
      alertId: 'alert-9',
      initialMessage: '继续验证这条证据链'
    })

    expect(store.take({ symbol: 'BTC-USDT' })).toMatchObject({
      symbol: 'SOL-USDT',
      alertId: 'alert-9',
      initialMessage: '继续验证这条证据链'
    })
    expect(store.pendingContext).toBeNull()
    expect(store.take({ symbol: 'ETH-USDT' })).toMatchObject({
      kind: 'GENERAL',
      symbol: 'ETH-USDT',
      initialMessage: ''
    })
  })
})
