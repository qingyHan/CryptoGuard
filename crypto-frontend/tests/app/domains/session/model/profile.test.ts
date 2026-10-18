import { describe, expect, it } from 'vitest'

import { hasAnyRole, roleLabel } from '@/domains/session'

describe('hasAnyRole', () => {
  it('lets everyone through when nothing is required', () => {
    expect(hasAnyRole([], undefined)).toBe(true)
    expect(hasAnyRole([], [])).toBe(true)
  })

  it('needs one of the required roles, comparing them normalised', () => {
    expect(hasAnyRole(['ROLE_OPS'], ['ROLE_ADMIN', 'ROLE_OPS'])).toBe(true)
    expect(hasAnyRole([' ops '], ['ROLE_OPS'])).toBe(true)
    expect(hasAnyRole(['ROLE_ADMIN'], ['admin'])).toBe(true)
    expect(hasAnyRole(['ROLE_USER'], ['ROLE_ADMIN', 'ROLE_OPS'])).toBe(false)
    expect(hasAnyRole([], ['ROLE_USER'])).toBe(false)
  })
})

describe('roleLabel', () => {
  it('names the known roles in Chinese and leaves others as the backend names them', () => {
    expect(roleLabel('ROLE_ADMIN')).toBe('管理员')
    expect(roleLabel('ops')).toBe('运维')
    expect(roleLabel('ROLE_USER')).toBe('用户')
    expect(roleLabel('auditor')).toBe('ROLE_AUDITOR')
  })
})
