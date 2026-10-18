import type { ReactNode } from 'react'

interface Option<T extends string> {
  value: T
  label: string
  /** A second line under the label: what choosing it means. */
  description?: string
}

export interface OptionGroupProps<T extends string> {
  /** Names the group for assistive technology; shown as its heading. */
  legend: string
  /** Shared by the radios, so the arrow keys move between them. */
  name: string
  value: T
  options: readonly Option<T>[]
  onChange: (value: T) => void
  /** Extra content under the options, such as a live preview of the choice. */
  footer?: ReactNode
}

/**
 * A single choice among a few options, drawn as cards. Native radio inputs carry the semantics and
 * the keyboard behaviour (Tab into the group, arrow keys between options); the cards only style them.
 */
export function OptionGroup<T extends string>({
  legend,
  name,
  value,
  options,
  onChange,
  footer,
}: OptionGroupProps<T>): React.JSX.Element {
  return (
    <fieldset className="flex min-w-0 flex-col gap-3">
      <legend className="mb-3 text-sm font-medium text-text-1">{legend}</legend>
      <div className="grid gap-2 sm:grid-cols-3">
        {options.map((option) => (
          <label
            key={option.value}
            className="flex cursor-pointer gap-3 rounded-control border border-rule bg-ink-1 p-3 transition-colors duration-150 ease-out hover:border-rule-strong has-checked:border-brand has-checked:bg-ink-2 has-focus-visible:outline-2 has-focus-visible:outline-offset-2 has-focus-visible:outline-brand"
          >
            <input
              type="radio"
              name={name}
              value={option.value}
              checked={option.value === value}
              onChange={() => {
                onChange(option.value)
              }}
              className="mt-0.5 size-4 shrink-0 accent-brand focus-visible:outline-none"
            />
            <span className="flex flex-col gap-0.5">
              <span className="text-sm text-text-1">{option.label}</span>
              {option.description !== undefined && <span className="text-xs text-text-2">{option.description}</span>}
            </span>
          </label>
        ))}
      </div>
      {footer}
    </fieldset>
  )
}
