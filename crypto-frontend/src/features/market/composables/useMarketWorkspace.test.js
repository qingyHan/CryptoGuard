import { describe, expect, it } from 'vitest'
import { createLatestRequestGate } from './useMarketWorkspace'

describe('createLatestRequestGate', () => {
  it('rejects an older funding completion after a newer symbol request starts', () => {
    const gate = createLatestRequestGate()
    const btcRequest = gate.begin()
    const ethRequest = gate.begin()

    expect(gate.isCurrent(ethRequest)).toBe(true)
    expect(gate.isCurrent(btcRequest)).toBe(false)
  })

  it('invalidates an outstanding request during teardown', () => {
    const gate = createLatestRequestGate()
    const request = gate.begin()

    gate.invalidate()

    expect(gate.isCurrent(request)).toBe(false)
  })
})
