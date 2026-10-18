import { useId } from 'react'

export interface SwitchProps {
  label: string
  checked: boolean
  onChange: (checked: boolean) => void
  disabled?: boolean
  /** Show the label next to the switch; otherwise it only names it for assistive technology. */
  showLabel?: boolean
}

/** On or off, applied at once (no save step). A native checkbox with the switch role. */
export function Switch({
  label,
  checked,
  onChange,
  disabled = false,
  showLabel = false,
}: SwitchProps): React.JSX.Element {
  const id = useId()
  return (
    <span className="inline-flex items-center gap-2">
      <span className="relative inline-flex">
        <input
          id={id}
          type="checkbox"
          role="switch"
          aria-checked={checked}
          checked={checked}
          disabled={disabled}
          onChange={(event) => {
            onChange(event.target.checked)
          }}
          className="peer h-[18px] w-8 cursor-pointer appearance-none rounded-full border border-rule-strong bg-ink-2 transition-colors duration-150 ease-out checked:border-brand checked:bg-brand disabled:cursor-not-allowed disabled:opacity-50"
        />
        <span
          aria-hidden="true"
          className="pointer-events-none absolute top-[3px] left-[3px] size-3 rounded-full bg-text-3 transition-transform duration-150 ease-out peer-checked:translate-x-3.5 peer-checked:bg-on-brand"
        />
      </span>
      <label htmlFor={id} className={showLabel ? 'text-sm text-text-1' : 'sr-only'}>
        {label}
      </label>
    </span>
  )
}
