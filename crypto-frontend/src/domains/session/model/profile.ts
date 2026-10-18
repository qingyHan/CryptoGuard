/** The signed-in user, as the rest of the application sees it. */
export interface UserProfile {
  userId: number
  tenantId: number | null
  username: string
  /** Falls back to the username when the account has no display name. */
  displayName: string
  /** Normalised: upper case, with the `ROLE_` prefix. */
  roles: string[]
}

export interface Credentials {
  username: string
  password: string
}

/** `admin`, ` role_ops ` and `ROLE_ADMIN` name the same roles as `ROLE_ADMIN` and `ROLE_OPS`. */
export function normaliseRole(role: string): string {
  const upper = role.trim().toUpperCase()
  return upper.startsWith('ROLE_') ? upper : `ROLE_${upper}`
}
