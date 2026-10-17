import { describe, expect, it } from 'vitest'

import { cn } from './cn'

describe('cn', () => {
  it('drops empty and falsy parts', () => {
    expect(cn('a', false, null, undefined, '', 'b')).toBe('a b')
  })

  it('keeps a design-token type size alongside a design-token text colour', () => {
    expect(cn('text-readout text-text-1')).toBe('text-readout text-text-1')
    expect(cn('text-2xs', 'text-critical-fg')).toBe('text-2xs text-critical-fg')
  })

  it('lets the later of two conflicting token classes win', () => {
    expect(cn('text-sm', 'text-readout')).toBe('text-readout')
    expect(cn('text-text-2', 'text-text-1')).toBe('text-text-1')
    expect(cn('rounded-cell', 'rounded-panel')).toBe('rounded-panel')
    expect(cn('bg-ink-1', 'bg-ink-2')).toBe('bg-ink-2')
    expect(cn('shadow-overlay', 'shadow-none')).toBe('shadow-none')
  })

  it('resolves stock spacing conflicts', () => {
    expect(cn('h-9 px-4', 'px-6')).toBe('h-9 px-6')
  })
})
