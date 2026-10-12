import { beforeEach, describe, expect, it, vi } from 'vitest'

const request = vi.hoisted(() => vi.fn())
vi.mock('@/utils/request', () => ({ default: request }))

describe('data lineage API', () => {
  beforeEach(() => request.mockReset())
  it('uses the distinct node and link endpoints', async () => {
    request
      .mockResolvedValueOnce([{ id: 'source' }])
      .mockResolvedValueOnce([{ source: 'source', target: 'sink' }])
    const { getLineageNodes, getLineageLinks } = await import('./dataLineage')
    await expect(getLineageNodes()).resolves.toEqual([{ id: 'source' }])
    await expect(getLineageLinks()).resolves.toEqual([{ source: 'source', target: 'sink' }])
    expect(request).toHaveBeenNthCalledWith(1, { url: '/lineage/nodes', method: 'get' })
    expect(request).toHaveBeenNthCalledWith(2, { url: '/lineage/links', method: 'get' })
  })
})
