/**
 * Shapes of the authentication responses (backend AuthTokenResponse and AuthUserProfile), checked
 * only for the fields the application uses; anything else in the payload is ignored. Read by hand
 * rather than with a schema library: this module is part of every first screen, sign-in included,
 * and a schema library would cost that screen more than these few checks.
 */

export interface UserProfileDto {
  userId: number
  tenantId?: number | null | undefined
  username: string
  displayName?: string | null | undefined
  roles?: string[] | null | undefined
}

export interface AuthTokenDto {
  accessToken: string
  user: UserProfileDto
}

export interface RenewedTokenDto {
  accessToken: string
  user?: UserProfileDto | null | undefined
}

type Fields = Readonly<Record<string, unknown>>

function fieldsOf(value: unknown, what: string): Fields {
  if (typeof value !== 'object' || value === null || Array.isArray(value))
    throw new TypeError(`${what} is not an object.`)
  return Object.fromEntries(Object.entries(value))
}

const isNumber = (value: unknown): value is number => typeof value === 'number' && Number.isFinite(value)

/** A field that may be missing or null, and otherwise must pass `check`. */
function optional<T>(value: unknown, check: (value: unknown) => value is T, what: string): T | null | undefined {
  if (value === undefined || value === null) return value
  if (!check(value)) throw new TypeError(`${what} has the wrong type.`)
  return value
}

const isString = (value: unknown): value is string => typeof value === 'string'
const isStringList = (value: unknown): value is string[] => Array.isArray(value) && value.every(isString)

export function userProfileOf(value: unknown): UserProfileDto {
  const fields = fieldsOf(value, 'The user profile')
  const { userId, username } = fields
  if (!isNumber(userId)) throw new TypeError('The user profile has no numeric userId.')
  if (!isString(username)) throw new TypeError('The user profile has no username.')
  return {
    userId,
    tenantId: optional(fields['tenantId'], isNumber, 'tenantId'),
    username,
    displayName: optional(fields['displayName'], isString, 'displayName'),
    roles: optional(fields['roles'], isStringList, 'roles'),
  }
}

function accessTokenOf(fields: Fields): string {
  const token = fields['accessToken']
  if (!isString(token) || token === '') throw new TypeError('The response has no access token.')
  return token
}

export function authTokenOf(value: unknown): AuthTokenDto {
  const fields = fieldsOf(value, 'The sign-in response')
  return { accessToken: accessTokenOf(fields), user: userProfileOf(fields['user']) }
}

/** The refresh token is not part of it: the backend sends that only as an HttpOnly cookie. */
export function renewedTokenOf(value: unknown): RenewedTokenDto {
  const fields = fieldsOf(value, 'The renewal response')
  const user = fields['user']
  return {
    accessToken: accessTokenOf(fields),
    user: user === undefined || user === null ? user : userProfileOf(user),
  }
}
