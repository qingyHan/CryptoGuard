import { CaretDownIcon } from '@phosphor-icons/react/dist/csr/CaretDown'
import type { Ref, SelectHTMLAttributes } from 'react'

import { cn } from '@/shared/lib/cn'

export interface SelectProps extends Omit<SelectHTMLAttributes<HTMLSelectElement>, 'size'> {
  /** md (36px) beside other controls; sm (32px) inside a toolbar of small ones. */
  size?: 'sm' | 'md'
  ref?: Ref<HTMLSelectElement>
}

/**
 * A choice from a list: the browser's own select, so the keyboard, screen readers and phone pickers work
 * as they always do, drawn like every other control — 36px tall, the control border and radius, and a
 * fine caret of its own. `className` sizes it (a width); the look stays shared.
 */
export function Select({ className, size = 'md', ref, children, ...props }: SelectProps): React.JSX.Element {
  return (
    <span className={cn('relative inline-flex min-w-0', className)}>
      <select
        ref={ref}
        className={`w-full min-w-0 cursor-pointer appearance-none truncate rounded-control border border-rule-strong bg-ink-1 pr-8 text-sm text-text-1 transition-colors duration-150 ease-out hover:border-text-3 focus-visible:border-brand disabled:cursor-not-allowed disabled:opacity-50 ${size === 'sm' ? 'h-8 pl-2.5' : 'h-9 pl-3'}`}
        {...props}
      >
        {children}
      </select>
      <CaretDownIcon
        size={14}
        aria-hidden="true"
        className="pointer-events-none absolute top-1/2 right-2.5 -translate-y-1/2 text-text-3"
      />
    </span>
  )
}

export interface SelectFieldProps<T extends string> {
  label: string
  value: T | undefined
  /** The choice that means no condition («全部…»); absent when one of `options` must be chosen. */
  any?: string | undefined
  options: readonly { value: T; label: string }[]
  onChange: (value: T | undefined) => void
  /** Sizes the field (a width). */
  className?: string | undefined
}

/** A labelled choice, as filter bars use: the label above, the select below, both from the shared look. */
export function SelectField<T extends string>({
  label,
  value,
  any,
  options,
  onChange,
  className,
}: SelectFieldProps<T>): React.JSX.Element {
  return (
    <label className={cn('flex min-w-0 flex-col gap-1.5 text-sm text-text-2', className)}>
      {label}
      <Select
        value={value ?? ''}
        onChange={(event) => {
          onChange(options.find((option) => option.value === event.target.value)?.value)
        }}
      >
        {any !== undefined && <option value="">{any}</option>}
        {options.map((option) => (
          <option key={option.value} value={option.value}>
            {option.label}
          </option>
        ))}
      </Select>
    </label>
  )
}
