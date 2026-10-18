import type { ReactNode } from 'react'

/** A key or key combination, drawn as a keycap. */
export function Kbd({ children }: { children: ReactNode }): React.JSX.Element {
  return (
    <kbd className="inline-flex h-5 min-w-5 items-center justify-center rounded-cell border border-rule bg-ink-2 px-1 font-sans text-2xs text-text-2">
      {children}
    </kbd>
  )
}
