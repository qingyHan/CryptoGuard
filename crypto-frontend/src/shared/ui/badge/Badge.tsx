import type { ReactNode } from 'react'

/** A short neutral label, such as a role. Semantic badges (severity, trust) have their own components. */
export function Badge({ children }: { children: ReactNode }): React.JSX.Element {
  return (
    <span className="inline-flex h-5 items-center rounded-cell border border-rule bg-ink-2 px-1.5 text-xs text-text-2">
      {children}
    </span>
  )
}
