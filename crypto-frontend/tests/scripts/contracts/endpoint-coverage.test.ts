import { describe, expect, it } from 'vitest'

import { missingFromBackend } from '../../../scripts/contracts/endpoint-coverage.ts'

describe('declared endpoints against the backend’s controllers [FR-32]', () => {
  const backend = [
    { method: 'GET', path: '/alerts' },
    { method: 'PUT', path: '/alerts/{}/resolve' },
  ]

  it('passes an endpoint the backend has, whatever its parameter was named', () => {
    expect(missingFromBackend([{ method: 'PUT', path: '/alerts/{}/resolve', source: 'a.ts' }], backend)).toEqual([])
  })

  it('reports one the backend does not have, or has under another method', () => {
    const declared = [
      { method: 'GET', path: '/alerts/batch-resolve', source: 'a.ts' },
      { method: 'POST', path: '/alerts', source: 'b.ts' },
    ]
    expect(missingFromBackend(declared, backend)).toEqual(declared)
  })
})
