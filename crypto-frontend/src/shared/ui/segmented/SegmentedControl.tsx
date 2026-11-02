export interface SegmentedControlProps<T extends string> {
  /** Names the choice for assistive technology, e.g. 「K 线周期」. */
  label: string
  name: string
  value: T
  options: readonly { value: T; label: string }[]
  onChange: (value: T) => void
}

/**
 * A compact single choice among a few short options (a period, a symbol). Native radios carry the
 * keyboard behaviour; the pill only styles them.
 */
export function SegmentedControl<T extends string>({
  label,
  name,
  value,
  options,
  onChange,
}: SegmentedControlProps<T>): React.JSX.Element {
  return (
    <fieldset className="inline-flex max-w-full min-w-0 gap-0.5 overflow-x-auto rounded-control border border-rule bg-ink-2 p-1">
      <legend className="sr-only">{label}</legend>
      {options.map((option) => (
        <label
          key={option.value}
          className="flex h-7 shrink-0 cursor-pointer items-center rounded-cell px-3 text-xs whitespace-nowrap text-text-2 transition-colors duration-150 ease-out has-checked:bg-ink-1 has-checked:font-medium has-checked:text-text-1 has-checked:ring-1 has-checked:ring-rule-strong/40 has-focus-visible:outline-2 has-focus-visible:outline-brand"
        >
          <input
            type="radio"
            name={name}
            value={option.value}
            checked={option.value === value}
            onChange={() => {
              onChange(option.value)
            }}
            className="sr-only"
          />
          {option.label}
        </label>
      ))}
    </fieldset>
  )
}
