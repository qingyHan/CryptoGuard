/**
 * The investigation question a reader was writing and has not sent, kept per account in this browser so
 * that it survives a reload. It is kept only for a known account: without one it is not read or written,
 * and one account never sees another's draft.
 */

const keyOf = (userId: number): string | undefined =>
  Number.isSafeInteger(userId) && userId > 0 ? `cg.copilot.draft.${String(userId)}` : undefined

export function readDraft(userId: number | undefined): string {
  const key = userId === undefined ? undefined : keyOf(userId)
  if (key === undefined) return ''
  try {
    return localStorage.getItem(key) ?? ''
  } catch {
    return ''
  }
}

/** Keeps `text` as the account's draft; an empty draft is forgotten. */
export function saveDraft(userId: number | undefined, text: string): void {
  const key = userId === undefined ? undefined : keyOf(userId)
  if (key === undefined) return
  try {
    if (text === '') localStorage.removeItem(key)
    else localStorage.setItem(key, text)
  } catch {
    // Storage refused (quota, privacy mode): the draft holds for this page view only.
  }
}
