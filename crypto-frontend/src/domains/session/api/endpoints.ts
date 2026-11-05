import { endpoint } from '@/shared/lib/http'

/** Authentication endpoints (backend AuthController). Signing in and renewing use no access token. */
export const sessionEndpoints = {
  login: endpoint('POST', '/auth/login', { auth: false }),
  refresh: endpoint('POST', '/auth/refresh', { auth: false }),
  me: endpoint('GET', '/auth/me'),
  /** Revokes the refresh token (cookie) and, when sent, the access token's id; clears the cookie. */
  logout: endpoint('POST', '/auth/logout'),
  logoutAll: endpoint('POST', '/auth/logout-all'),
}
