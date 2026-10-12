import { describe, expect, it, vi } from 'vitest'
import { parseSystemConsoles, getSystemConsoles } from './systemConsoles'
import request from '@/utils/request'
vi.mock('@/utils/request', () => ({ default: vi.fn() }))
const fixture = () =>
  ['flink', 'grafana', 'prometheus'].map((id) => ({
    id,
    name: id,
    status: id === 'flink' ? 'RUNNING' : 'UNKNOWN',
    checkScope: id === 'flink' ? 'REQUIRED_FLINK_JOBS' : 'NOT_CHECKED',
    checkedAt: id === 'flink' ? Date.now() : null,
    reason: id === 'flink' ? 'REQUIRED_JOBS_RUNNING' : 'NO_PROBE',
    consoleUrl: 'https://ops.example.com/' + id,
    linkState: 'CONFIGURED',
    accessRoles: ['ROLE_ADMIN', 'ROLE_OPS']
  }))
describe('system consoles contract', () => {
  it.each([
    'javascript:alert(1)',
    'https://user:secret@example.com',
    'https://example.com/?key=secret',
    '/relative'
  ])('rejects unsafe URL %s', (url) => {
    const raw = fixture()
    raw[0].consoleUrl = url
    expect(() => parseSystemConsoles(raw)).toThrow()
  })
  it('does not accept health or a check time for unprobed services', () => {
    const raw = fixture()
    raw[1].status = 'RUNNING'
    expect(() => parseSystemConsoles(raw)).toThrow()
    raw[1].status = 'UNKNOWN'
    raw[1].checkedAt = Date.now()
    expect(() => parseSystemConsoles(raw)).toThrow()
  })
  it('preserves missing links without inventing addresses', () => {
    const raw = fixture()
    raw[0].consoleUrl = null
    raw[0].linkState = 'NOT_CONFIGURED'
    expect(parseSystemConsoles(raw)[0].consoleUrl).toBeNull()
  })
  it('uses the read-only endpoint', async () => {
    request.mockResolvedValueOnce(fixture())
    await getSystemConsoles()
    expect(request).toHaveBeenCalledWith({
      url: '/admin/system/consoles',
      method: 'get',
      errorFeedback: 'inline'
    })
  })
})
