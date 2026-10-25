import { afterEach, describe, expect, it, vi } from 'vitest'

import {
  paperAccountsSnapshot,
  readPaperAccounts,
  rememberPaperAccount,
  subscribePaperAccounts,
} from '@/shared/lib/storage'

afterEach(() => {
  localStorage.clear()
  vi.restoreAllMocks()
})

const account = (accountId: string, at: number) => ({ accountId, symbol: 'BTC-USDT', strategy: 'MANUAL', at })

describe('the paper accounts remembered in this browser', () => {
  it('keeps them per account, newest first, each once, at most 20', () => {
    rememberPaperAccount(7, account('a', 1))
    rememberPaperAccount(7, account('b', 2))
    rememberPaperAccount(7, account('a', 3))
    rememberPaperAccount(8, account('c', 4))
    expect(readPaperAccounts(7).map((each) => each.accountId)).toEqual(['a', 'b'])
    expect(readPaperAccounts(8).map((each) => each.accountId)).toEqual(['c'])
    for (let index = 0; index < 25; index += 1) rememberPaperAccount(9, account(`x${String(index)}`, index))
    expect(readPaperAccounts(9)).toHaveLength(20)
    expect(readPaperAccounts(9)[0]?.accountId).toBe('x24')
  })

  it('keeps nothing without an account, and reads a broken store as empty', () => {
    rememberPaperAccount(undefined, account('a', 1))
    rememberPaperAccount(0, account('a', 1))
    expect(localStorage.length).toBe(0)
    expect(readPaperAccounts(undefined)).toEqual([])
    expect(paperAccountsSnapshot(undefined)).toBe('')
    localStorage.setItem('cg.paper.accounts.7', '{not json')
    expect(readPaperAccounts(7)).toEqual([])
    localStorage.setItem(
      'cg.paper.accounts.7',
      JSON.stringify([{ accountId: 'a', at: 1 }, { accountId: '' }, 'x', { at: 2 }]),
    )
    expect(readPaperAccounts(7)).toEqual([{ accountId: 'a', symbol: undefined, strategy: undefined, at: 1 }])
    localStorage.setItem('cg.paper.accounts.7', JSON.stringify({ accountId: 'a' }))
    expect(readPaperAccounts(7)).toEqual([])
  })

  it('tells its subscribers when an account is remembered, even when storage refuses it', () => {
    const changed = vi.fn<() => void>()
    const stop = subscribePaperAccounts(changed)
    rememberPaperAccount(7, account('a', 1))
    expect(changed).toHaveBeenCalledTimes(1)
    expect(paperAccountsSnapshot(7)).toContain('"accountId":"a"')
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('quota')
    })
    rememberPaperAccount(7, account('b', 2))
    expect(changed).toHaveBeenCalledTimes(2)
    expect(readPaperAccounts(7).map((each) => each.accountId)).toEqual(['a'])
    stop()
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('denied')
    })
    expect(paperAccountsSnapshot(7)).toBe('')
    rememberPaperAccount(7, account('c', 3))
    expect(changed).toHaveBeenCalledTimes(2)
  })
})
