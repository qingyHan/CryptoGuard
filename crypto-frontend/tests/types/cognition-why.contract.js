/** @typedef {import('../../src/contracts/cognition').WhyResponse} WhyResponse */

/** @type {WhyResponse} */
export const validWhyResponse = {
  summary: '主导因素来自跨源价格异常 [node-1]。',
  drivers: [{ claim: '价格偏离 [node-1]', evidenceIds: ['node-1'], confidence: 0.91 }],
  counterEvidence: [{ claim: '成交量未同步放大 [node-2]', evidenceIds: ['node-2'] }],
  analogies: [
    { caseId: 'case-1', postOutcomePct: null, outcomeStatus: 'pending', similarity: 0.82 }
  ],
  nodes: [
    {
      graphId: 'graph-1',
      nodeId: 'node-1',
      nodeType: 'KLINE_SNAPSHOT',
      payload: '{"close": 100}',
      relevanceScore: 0.95,
      provenance: 'OBSERVED',
      createdAt: '2026-09-09T00:00:00Z'
    }
  ],
  model: 'why-engine',
  executionPath: 'llm',
  degradedReason: undefined,
  tokensIn: 120,
  tokensOut: 80,
  latencyMs: 240,
  correlationId: 'corr-1'
}

/** @type {WhyResponse} */
export const invalidWhyResponse = {
  // @ts-expect-error confidence must be a number
  drivers: [{ claim: 'invalid', confidence: 'high' }]
}
