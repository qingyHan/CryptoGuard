import { endpoint } from '@/shared/lib/http'

/** Account endpoints (backend AuthController). Creating an account needs no session and issues no token. */
export const accountEndpoints = {
  register: endpoint('POST', '/auth/register', { auth: false }),
}
