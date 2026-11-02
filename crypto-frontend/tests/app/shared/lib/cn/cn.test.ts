import { describe, expect, it } from 'vitest'

import { cn } from '@/shared/lib/cn/cn'

describe('cn', () => {
  it('drops empty and falsy parts', () => {
    expect(cn('a', false, null, undefined, '', 'b')).toBe('a b')
  })

  it('keeps every class in order, leaving conflicts to the component design rule', () => {
    expect(cn('h-9 px-4', 'w-full')).toBe('h-9 px-4 w-full')
    expect(cn('text-sm', 'text-readout')).toBe('text-sm text-readout')
  })
})
