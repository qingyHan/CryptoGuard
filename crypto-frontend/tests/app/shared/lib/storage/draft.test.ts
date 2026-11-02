import { afterEach, describe, expect, it, vi } from 'vitest'

import { readDraft, saveDraft } from '@/shared/lib/storage'

afterEach(() => {
  localStorage.clear()
  vi.restoreAllMocks()
})

describe('the investigation draft', () => {
  it('is kept per account, never read from the old shared key, and not kept without an account [C-C7-17]', () => {
    localStorage.setItem('copilot:chat:draft', '旧版草稿')
    expect(readDraft(7)).toBe('')

    saveDraft(7, '账号 7 的草稿')
    saveDraft(8, '账号 8 的草稿')
    expect(readDraft(7)).toBe('账号 7 的草稿')
    expect(readDraft(8)).toBe('账号 8 的草稿')

    const before = localStorage.length
    saveDraft(undefined, '无主草稿')
    saveDraft(0, '无效账号')
    saveDraft(1.5, '无效账号')
    expect(localStorage.length).toBe(before)
    expect(readDraft(undefined)).toBe('')
    expect(readDraft(-1)).toBe('')
  })

  it('forgets an emptied draft', () => {
    saveDraft(7, '草稿')
    saveDraft(7, '')
    expect(localStorage.length).toBe(0)
  })

  it('holds for the page view when storage refuses', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('quota', 'QuotaExceededError')
    })
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError')
    })
    expect(() => {
      saveDraft(7, '草稿')
    }).not.toThrow()
    expect(readDraft(7)).toBe('')
  })
})
