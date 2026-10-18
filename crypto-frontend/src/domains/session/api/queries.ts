import { mutationOptions, queryOptions } from '@tanstack/react-query'

import { ApiError, clientOf, type ApiErrorKind, type HttpClient } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'
import type { Renewal } from '@/shared/lib/session'

import type { Credentials } from '../model/profile'
import { login, refresh, toLoginFailure } from './session-api'

const sessionKeys = {
  all: ['session'] as const,
  me: () => [...sessionKeys.all, 'me'] as const,
  renewal: () => [...sessionKeys.all, 'renewal'] as const,
}

/**
 * Signs in and stores the token in this tab, then caches the user. Sign-in holds the same cross-tab
 * lock as renewal, so no tab rotates the refresh cookie while the new one is being issued; the login
 * endpoint never renews (auth: false), so nothing inside can wait for that lock again. If the session
 * changed while the request was in flight, the token is not stored. Failures reach the caller as
 * LoginFailure.
 */
const loginMutation = (platform: Platform) =>
  mutationOptions({
    mutationKey: [...sessionKeys.all, 'login'],
    mutationFn: (credentials: Credentials) =>
      platform.session.exclusive(async () => {
        const revision = platform.session.revision()
        try {
          const signedIn = await login(clientOf(platform.transport), credentials)
          platform.session.signIn(signedIn.accessToken, signedIn.user.userId, revision)
          return signedIn.user
        } catch (error) {
          throw toLoginFailure(error)
        }
      }),
    onSuccess: (user, _credentials, _result, context) => {
      context.client.setQueryData(sessionKeys.me(), user)
    },
  })

/** Failures that mean the refresh cookie is missing, expired or already used: the user must sign in again. */
const REJECTED: ReadonlySet<ApiErrorKind> = new Set(['unauthorized', 'forbidden', 'business'])

/**
 * A new access token from the refresh cookie and the user it was issued for, or null when the backend
 * rejects the renewal. Any other failure (network, server, rate limit) is thrown. Never cached.
 */
const renewalQuery = (http: HttpClient) =>
  queryOptions({
    queryKey: sessionKeys.renewal(),
    queryFn: async ({ signal }): Promise<Renewal | null> => {
      try {
        const renewed = await refresh(http, signal)
        return { token: renewed.accessToken, subject: renewed.user?.userId }
      } catch (error) {
        if (error instanceof ApiError && REJECTED.has(error.kind)) return null
        throw error
      }
    },
    staleTime: 0,
    gcTime: 0,
    retry: false,
  })

export const sessionQueries = { renewal: renewalQuery }

export const sessionMutations = { login: loginMutation }
