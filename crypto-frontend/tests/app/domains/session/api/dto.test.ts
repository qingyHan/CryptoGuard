import { describe, expect, it } from 'vitest'

import { authTokenOf, renewedTokenOf, userProfileOf } from '@/domains/session/api/dto'

const profile = { userId: 7, username: 'analyst' }

describe('userProfileOf', () => {
  it('reads the fields the application uses, leaving optional ones absent or null as they came', () => {
    expect(userProfileOf({ ...profile, extra: 'ignored' })).toEqual({
      userId: 7,
      tenantId: undefined,
      username: 'analyst',
      displayName: undefined,
      roles: undefined,
    })
    expect(
      userProfileOf({ ...profile, tenantId: null, displayName: '值守分析员', roles: ['ROLE_USER', 'ROLE_OPS'] }),
    ).toEqual({
      userId: 7,
      tenantId: null,
      username: 'analyst',
      displayName: '值守分析员',
      roles: ['ROLE_USER', 'ROLE_OPS'],
    })
  })

  it.each([
    ['not an object', 'analyst'],
    ['an array', [profile]],
    ['no user id', { username: 'analyst' }],
    ['a user id that is text', { userId: '7', username: 'analyst' }],
    ['a user id that is not finite', { userId: Number.POSITIVE_INFINITY, username: 'analyst' }],
    ['no username', { userId: 7 }],
    ['a tenant id that is text', { ...profile, tenantId: '1' }],
    ['a display name that is a number', { ...profile, displayName: 3 }],
    ['roles that are not all text', { ...profile, roles: ['ROLE_USER', 1] }],
    ['roles that are not a list', { ...profile, roles: 'ROLE_USER' }],
  ])('refuses a profile with %s', (_, value) => {
    expect(() => userProfileOf(value)).toThrow(TypeError)
  })
})

describe('authTokenOf', () => {
  it('reads the access token and the profile', () => {
    expect(authTokenOf({ accessToken: 'token', tokenType: 'Bearer', user: profile })).toMatchObject({
      accessToken: 'token',
      user: { userId: 7, username: 'analyst' },
    })
  })

  it.each([
    ['an empty token', { accessToken: '', user: profile }],
    ['no token', { user: profile }],
    ['no profile', { accessToken: 'token' }],
    ['a profile that cannot be read', { accessToken: 'token', user: { userId: 7 } }],
  ])('refuses a sign-in answer with %s', (_, value) => {
    expect(() => authTokenOf(value)).toThrow(TypeError)
  })
})

describe('renewedTokenOf', () => {
  it('needs only the token; a missing or null profile does not end the session', () => {
    expect(renewedTokenOf({ accessToken: 'token' })).toEqual({ accessToken: 'token', user: undefined })
    expect(renewedTokenOf({ accessToken: 'token', user: null })).toEqual({ accessToken: 'token', user: null })
    expect(renewedTokenOf({ accessToken: 'token', user: profile }).user).toMatchObject({ userId: 7 })
  })

  it('refuses an answer without a token, or with a profile that cannot be read', () => {
    expect(() => renewedTokenOf({ user: profile })).toThrow(TypeError)
    expect(() => renewedTokenOf({ accessToken: 'token', user: { username: 'analyst' } })).toThrow(TypeError)
  })
})
