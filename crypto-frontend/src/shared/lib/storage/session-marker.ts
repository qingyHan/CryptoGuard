/**
 * The sign-in/sign-out marker the session leaves for pages that were frozen when the announcement went
 * out (shared/lib/session). It holds an opaque random value, never a token or a user.
 */

const SESSION_MARKER_KEY = 'cg.session-change'

export interface SessionMarkerStore {
  /** The current marker; null when there is none or storage cannot be read. */
  read: () => string | null
  write: (value: string) => void
}

/** The marker in localStorage, or null where the browser offers no localStorage. */
export function sessionMarkerStore(): SessionMarkerStore | null {
  if (typeof localStorage === 'undefined') return null
  return {
    read() {
      try {
        return localStorage.getItem(SESSION_MARKER_KEY)
      } catch {
        return null
      }
    },
    write(value) {
      try {
        localStorage.setItem(SESSION_MARKER_KEY, value)
      } catch {
        // Storage refused (quota, privacy mode): the broadcast still reaches the tabs that are awake.
      }
    },
  }
}
