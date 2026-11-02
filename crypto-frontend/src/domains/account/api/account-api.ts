import { ApiError, type ApiErrorKind, type HttpClient } from '@/shared/lib/http'
import { businessMessage } from '@/shared/lib/errors'

import { RegisterFailure, type RegisterFailureKind } from '../model/register-failure'
import { accountEndpoints } from './endpoints'

export interface NewAccount {
  username: string
  password: string
  /** Optional, as the backend accepts it. */
  email: string
}

/** The created account's username, read from the profile the backend returns (AuthUserProfile). */
function createdUsername(data: unknown): string {
  if (typeof data === 'object' && data !== null && 'username' in data && typeof data.username === 'string') {
    return data.username
  }
  throw new TypeError('The registration response carries no username.')
}

/** Creates an account and returns its username. The display name starts as the username. */
export function register(http: HttpClient, account: NewAccount): Promise<string> {
  const email = account.email.trim()
  return http.send(accountEndpoints.register, {
    body: {
      username: account.username,
      password: account.password,
      displayName: account.username,
      ...(email === '' ? {} : { email }),
    },
    parse: createdUsername,
  })
}

const FAILURE_OF: Readonly<Record<ApiErrorKind, RegisterFailureKind>> = {
  business: 'rejected',
  network: 'unreachable',
  timeout: 'unreachable',
  'rate-limited': 'throttled',
  server: 'unavailable',
  contract: 'malformed',
  unauthorized: 'other',
  forbidden: 'other',
  'not-found': 'other',
  aborted: 'other',
}

/** A failed registration, in the sign-up form's terms. Only the backend's own message is shown to users. */
export function toRegisterFailure(error: unknown): RegisterFailure {
  if (!(error instanceof ApiError)) return new RegisterFailure('other', '')
  return new RegisterFailure(FAILURE_OF[error.kind], businessMessage(error) ?? '', error.traceId)
}
