import { describe, expect, it } from 'vitest'
import { canAccessRouteMeta, routes } from './index'

const childRoute = (path) => routes
  .flatMap(route => route.children || [])
  .find(route => route.path === path)

describe('router role metadata', () => {
  it('allows admin-only routes only for administrators', () => {
    const route = childRoute('symbol-management')

    expect(route.meta.roles).toEqual(['ROLE_ADMIN'])
    expect(canAccessRouteMeta(route.meta, ['ROLE_ADMIN'])).toBe(true)
    expect(canAccessRouteMeta(route.meta, ['ROLE_OPS'])).toBe(false)
    expect(canAccessRouteMeta(route.meta, ['ROLE_USER'])).toBe(false)
  })

  it('allows storage governance for admin and ops roles', () => {
    const route = childRoute('storage-governance')

    expect(route.meta.roles).toEqual(['ROLE_ADMIN', 'ROLE_OPS'])
    expect(canAccessRouteMeta(route.meta, ['ROLE_ADMIN'])).toBe(true)
    expect(canAccessRouteMeta(route.meta, ['ROLE_OPS'])).toBe(true)
    expect(canAccessRouteMeta(route.meta, ['ROLE_USER'])).toBe(false)
  })

  it('allows ordinary users to access routes without role metadata', () => {
    const route = childRoute('data-lineage')

    expect(route.meta.roles).toBeUndefined()
    expect(canAccessRouteMeta(route.meta, ['ROLE_USER'])).toBe(true)
  })
})
