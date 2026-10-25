/**
 * The paper accounts an account opened in this browser, newest first. The backend has no list of
 * them, so this is the only way back to an earlier one; it says so where it is shown. Kept only for a
 * known account, at most 20, and never shared between accounts.
 */

export interface RememberedAccount {
  accountId: string
  symbol: string | undefined
  strategy: string | undefined
  /** When it was last opened here (epoch ms). */
  at: number
}

const LIMIT = 20

const keyOf = (userId: number | undefined): string | undefined =>
  userId !== undefined && Number.isSafeInteger(userId) && userId > 0 ? `cg.paper.accounts.${String(userId)}` : undefined

const isRecord = (value: unknown): value is Readonly<Record<string, unknown>> =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

const textOrUndefined = (value: unknown): string | undefined =>
  typeof value === 'string' && value !== '' ? value : undefined

function entryOf(value: unknown): RememberedAccount | undefined {
  if (!isRecord(value)) return undefined
  const accountId = textOrUndefined(value['accountId'])
  const at = value['at']
  if (accountId === undefined || typeof at !== 'number') return undefined
  return { accountId, symbol: textOrUndefined(value['symbol']), strategy: textOrUndefined(value['strategy']), at }
}

const listeners = new Set<() => void>()

/** Calls `onChange` whenever an account is remembered; returns how to stop. */
export function subscribePaperAccounts(onChange: () => void): () => void {
  listeners.add(onChange)
  return () => {
    listeners.delete(onChange)
  }
}

/** The stored list as text: a stable snapshot to compare, read again only when it changes. */
export function paperAccountsSnapshot(userId: number | undefined): string {
  const key = keyOf(userId)
  if (key === undefined) return ''
  try {
    return localStorage.getItem(key) ?? ''
  } catch {
    return ''
  }
}

export function readPaperAccounts(userId: number | undefined): RememberedAccount[] {
  const text = paperAccountsSnapshot(userId)
  if (text === '') return []
  try {
    const parsed: unknown = JSON.parse(text)
    return Array.isArray(parsed) ? parsed.flatMap((item: unknown) => entryOf(item) ?? []).slice(0, LIMIT) : []
  } catch {
    return []
  }
}

/** Puts the account first, keeping at most 20, and tells the subscribers. */
export function rememberPaperAccount(userId: number | undefined, account: RememberedAccount): void {
  const key = keyOf(userId)
  if (key === undefined) return
  const list = [account, ...readPaperAccounts(userId).filter((each) => each.accountId !== account.accountId)].slice(
    0,
    LIMIT,
  )
  try {
    localStorage.setItem(key, JSON.stringify(list))
  } catch {
    // Storage refused (quota, privacy mode): the account is not remembered.
  }
  for (const listener of listeners) listener()
}
