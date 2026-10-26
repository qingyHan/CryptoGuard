import { useId, useState, type InputHTMLAttributes, type ReactNode, type Ref } from 'react'

import { cn } from '@/shared/lib/cn'

/**
 * Shared look of a single-line input, as the select's: 36px tall, control radius, control border on the
 * panel colour, a darker border on hover and the brand's on focus.
 * Horizontal padding is set by each field, so no two padding classes compete for the same side.
 */
const INPUT_CLASS =
  'h-9 w-full min-w-0 rounded-control border border-rule-strong bg-ink-1 text-sm text-text-1 transition-colors duration-150 ease-out hover:border-text-3 focus-visible:border-brand disabled:cursor-not-allowed disabled:opacity-50 aria-invalid:border-critical-fg'

export interface TextFieldProps extends Omit<InputHTMLAttributes<HTMLInputElement>, 'id' | 'aria-invalid'> {
  label: string
  /** Shown under the input and announced with it; marks the input invalid. */
  error?: string | undefined
  ref?: Ref<HTMLInputElement>
}

interface FieldShellProps {
  id: string
  label: string
  error: string | undefined
  errorId: string
  children: ReactNode
}

function FieldShell({ id, label, error, errorId, children }: FieldShellProps): React.JSX.Element {
  return (
    <div className="flex flex-col gap-1.5">
      <label htmlFor={id} className="text-sm font-medium text-text-1">
        {label}
      </label>
      {children}
      {error !== undefined && (
        <p id={errorId} className="text-xs text-critical-fg">
          {error}
        </p>
      )}
    </div>
  )
}

/** A labelled single-line input whose error is tied to it for assistive technology. */
export function TextField({ label, error, className, ref, ...props }: TextFieldProps): React.JSX.Element {
  const id = useId()
  const errorId = `${id}-error`
  return (
    <FieldShell id={id} label={label} error={error} errorId={errorId}>
      <input
        ref={ref}
        id={id}
        aria-invalid={error !== undefined}
        aria-describedby={error === undefined ? undefined : errorId}
        className={cn(INPUT_CLASS, 'px-3', className)}
        {...props}
      />
    </FieldShell>
  )
}

export type PasswordFieldProps = Omit<TextFieldProps, 'type'>

/**
 * A password input with a toggle button that shows what was typed. The button keeps one name and
 * reports its state with aria-pressed, as the WAI-ARIA toggle-button pattern asks.
 */
export function PasswordField({ label, error, className, ref, ...props }: PasswordFieldProps): React.JSX.Element {
  const id = useId()
  const errorId = `${id}-error`
  const [visible, setVisible] = useState(false)
  return (
    <FieldShell id={id} label={label} error={error} errorId={errorId}>
      <div className="relative">
        <input
          ref={ref}
          id={id}
          type={visible ? 'text' : 'password'}
          aria-invalid={error !== undefined}
          aria-describedby={error === undefined ? undefined : errorId}
          className={cn(INPUT_CLASS, 'pr-10 pl-3', className)}
          {...props}
        />
        <button
          type="button"
          aria-label="显示密码"
          aria-pressed={visible}
          onClick={() => {
            setVisible((shown) => !shown)
          }}
          className="absolute inset-y-0 right-0 flex w-9 items-center justify-center rounded-control text-text-2 hover:text-text-1"
        >
          <EyeIcon crossed={visible} />
        </button>
      </div>
    </FieldShell>
  )
}

function EyeIcon({ crossed }: { crossed: boolean }): React.JSX.Element {
  return (
    <svg width="16" height="16" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path
        d="M1.5 8s2.4-4.5 6.5-4.5S14.5 8 14.5 8s-2.4 4.5-6.5 4.5S1.5 8 1.5 8Z"
        stroke="currentColor"
        strokeWidth="1.3"
      />
      <circle cx="8" cy="8" r="2" stroke="currentColor" strokeWidth="1.3" />
      {crossed && <path d="M2.5 13.5 13.5 2.5" stroke="currentColor" strokeWidth="1.3" strokeLinecap="round" />}
    </svg>
  )
}
