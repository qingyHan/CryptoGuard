import type { OpenConnection } from '../realtime'
import type { Session } from '../session'

/**
 * The HTTP client as everything outside domain api/ modules sees it: a handle to pass on, with nothing
 * to call. Only shared/lib/http turns it back into a client (`clientOf`), and only domain api/ modules
 * may import that, so a page holding the platform still cannot send requests of its own.
 */
export interface Transport {
  readonly kind: 'transport'
}

/** The tab's services, created once by app/platform.ts and handed to routes, pages and domains. */
export interface Platform {
  session: Session
  transport: Transport
  /**
   * How realtime connections are opened, when not the default STOMP transport (tests pass a fake).
   * The connection itself belongs to the workspace shell, which creates it.
   */
  openRealtime?: OpenConnection | undefined
}
