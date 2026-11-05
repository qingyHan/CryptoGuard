import { describe, expect, it } from 'vitest'

import { runTagsFrom } from '@/domains/execution/model/run-tags'
import { sample } from '@test/fixtures/samples'

const captured = (): { runId: string; tags: unknown } => {
  const { body } = sample('backtests/run-tags')
  if (typeof body !== 'object' || body === null || !('data' in body)) throw new TypeError('No data.')
  const { data } = body
  if (typeof data !== 'object' || data === null || !('runId' in data) || typeof data.runId !== 'string')
    throw new TypeError('No run.')
  return { runId: data.runId, tags: 'tags' in data ? data.tags : undefined }
}

describe('run tags [FR-15→M98]', () => {
  it('reads each tag the backend stored, named in words where the key is known', () => {
    const { runId, tags } = captured()
    const read = runTagsFrom(runId, { runId, tags })
    expect(read.find((tag) => tag.key === 'data_version')).toMatchObject({ label: '数据版本' })
    expect(read.find((tag) => tag.key === 'code_version')).toEqual({
      key: 'code_version',
      label: '代码版本',
      value: '1.0.0',
    })
    expect(runTagsFrom('r', { runId: 'r', tags: { new_key: 'x' } })).toEqual([
      { key: 'new_key', label: 'new_key', value: 'x' },
    ])
    expect(runTagsFrom('r', { runId: 'r', tags: {} })).toEqual([])
  })

  it('refuses tags of another run, without tags, or with a value that is not text', () => {
    expect(() => runTagsFrom('r', { runId: 'other', tags: {} })).toThrow(TypeError)
    expect(() => runTagsFrom('r', { runId: 'r' })).toThrow(TypeError)
    expect(() => runTagsFrom('r', { runId: 'r', tags: { fee_rate: 0.001 } })).toThrow(TypeError)
  })
})
