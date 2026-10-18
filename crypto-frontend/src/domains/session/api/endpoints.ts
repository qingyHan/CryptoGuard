import { endpoint } from '@/shared/lib/http'

/** Authentication endpoints (backend AuthController). Signing in and renewing use no access token. */
export const sessionEndpoints = {
  login: endpoint('POST', '/auth/login', { auth: false }),
  refresh: endpoint('POST', '/auth/refresh', { auth: false }),
}
