import { ApiError, type ApiErrorKind, type HttpClient } from '@/shared/lib/http'
import { businessMessage } from '@/shared/lib/errors'
import { SessionChangedError } from '@/shared/lib/session'

import { LoginFailure, type LoginFailureKind } from '../model/login-failure'
import { normaliseRole, type Credentials, type UserProfile } from '../model/profile'
import { authTokenOf, renewedTokenOf, userProfileOf, type UserProfileDto } from './dto'
import { sessionEndpoints } from './endpoints'

export interface SignedIn {
  accessToken: string
  user: UserProfile
}

function toUserProfile(dto: UserProfileDto): UserProfile {
  const displayName = dto.displayName?.trim()
  return {
    userId: dto.userId,
    tenantId: dto.tenantId ?? null,
    username: dto.username,
    displayName: displayName === undefined || displayName === '' ? dto.username : displayName,
    roles: [...new Set((dto.roles ?? []).map(normaliseRole))],
  }
}

const toSignedIn = (data: unknown): SignedIn => {
  const dto = authTokenOf(data)
  return { accessToken: dto.accessToken, user: toUserProfile(dto.user) }
}

export function login(http: HttpClient, credentials: Credentials): Promise<SignedIn> {
  return http.send(sessionEndpoints.login, { body: credentials, parse: toSignedIn })
}

export interface Renewed {
  accessToken: string
  /** Present when the backend sends it along; the renewal does not depend on it. */
  user: UserProfile | undefined
}

/** Renews the access token from the HttpOnly refresh cookie. */
export function refresh(http: HttpClient, signal: AbortSignal): Promise<Renewed> {
  return http.send(sessionEndpoints.refresh, {
    signal,
    parse: (data) => {
      const dto = renewedTokenOf(data)
      return {
        accessToken: dto.accessToken,
        user: dto.user === undefined || dto.user === null ? undefined : toUserProfile(dto.user),
      }
    },
  })
}

/** The signed-in user as the backend knows them now (roles are re-read from the database on every request). */
export function fetchProfile(http: HttpClient, signal: AbortSignal): Promise<UserProfile> {
  return http.send(sessionEndpoints.me, { signal, parse: (data) => toUserProfile(userProfileOf(data)) })
}

/** Ends the session at the backend. The response carries no data. */
export function logout(http: HttpClient): Promise<void> {
  return http.send(sessionEndpoints.logout, { parse: () => undefined })
}

/**
 * Ends every session of the user at the backend (FR-26): every refresh token, and every access token
 * issued so far, including this tab's. The response carries no data.
 */
export function logoutEverywhere(http: HttpClient): Promise<void> {
  return http.send(sessionEndpoints.logoutAll, { parse: () => undefined })
}

/** How each request failure reads on the sign-in page. */
const FAILURE_OF: Readonly<Record<ApiErrorKind, LoginFailureKind>> = {
  unauthorized: 'rejected',
  network: 'unreachable',
  timeout: 'unreachable',
  'rate-limited': 'throttled',
  server: 'unavailable',
  contract: 'malformed',
  forbidden: 'other',
  'not-found': 'other',
  business: 'other',
  aborted: 'other',
}

/** A failed sign-in, in the sign-in page's terms. */
export function toLoginFailure(error: unknown): LoginFailure {
  if (error instanceof SessionChangedError) return new LoginFailure('session-changed', error.message)
  if (!(error instanceof ApiError)) return new LoginFailure('other', '')
  // Only the backend's words for a business refusal are shown to users; the rest is diagnostics.
  return new LoginFailure(FAILURE_OF[error.kind], businessMessage(error) ?? '', error.traceId)
}
