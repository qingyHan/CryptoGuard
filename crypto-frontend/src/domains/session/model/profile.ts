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

/** True when the user holds at least one of `required` (no requirement means everyone may). Roles are compared normalised. */
export function hasAnyRole(roles: readonly string[], required: readonly string[] | undefined): boolean {
  if (required === undefined || required.length === 0) return true
  const held = new Set(roles.map(normaliseRole))
  return required.some((role) => held.has(normaliseRole(role)))
}

const ROLE_LABELS: Readonly<Record<string, string>> = {
  ROLE_ADMIN: '管理员',
  ROLE_OPS: '运维',
  ROLE_USER: '用户',
}

/** How a role reads in the interface; a role the application does not know is shown as the backend names it. */
export function roleLabel(role: string): string {
  const normalised = normaliseRole(role)
  return ROLE_LABELS[normalised] ?? normalised
}
