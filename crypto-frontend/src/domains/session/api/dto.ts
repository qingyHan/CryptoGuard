/**
 * Shapes of the authentication responses (backend AuthTokenResponse and AuthUserProfile), checked
 * only for the fields the application uses; anything else in the payload is ignored. zod/mini keeps
 * the sign-in page within its first-load budget (docs/frontend-rebuild/03 §2).
 */
import * as z from 'zod/mini'

export const userProfileDto = z.object({
  userId: z.number(),
  tenantId: z.optional(z.nullable(z.number())),
  username: z.string(),
  displayName: z.optional(z.nullable(z.string())),
  roles: z.optional(z.nullable(z.array(z.string()))),
})

export type UserProfileDto = z.infer<typeof userProfileDto>

/** The refresh token is not part of it: the backend sends that only as an HttpOnly cookie. */
export const authTokenDto = z.object({
  accessToken: z.string().check(z.minLength(1)),
  user: userProfileDto,
})

/** A renewal needs only the new token; the profile is optional, so its absence never ends the session. */
export const renewedTokenDto = z.object({
  accessToken: z.string().check(z.minLength(1)),
  user: z.optional(z.nullable(userProfileDto)),
})
