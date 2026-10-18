import { cva } from 'class-variance-authority'

export type Severity = 'critical' | 'high' | 'medium' | 'low'

const LABEL: Readonly<Record<Severity, string>> = { critical: '严重', high: '高', medium: '中', low: '低' }

const markVariants = cva(
  'inline-flex items-center gap-[7px] text-sm font-medium whitespace-nowrap before:h-3.5 before:w-1 before:rounded-full before:bg-current',
  {
    variants: {
      severity: {
        critical: 'text-critical-fg',
        high: 'text-high-fg',
        medium: 'text-warning-fg',
        low: 'text-info-fg',
      },
    },
  },
)

/** A severity as a stripe and its word, so it reads without colour (04 §2.3). */
export function SeverityMark({ severity }: { severity: Severity }): React.JSX.Element {
  return <span className={markVariants({ severity })}>{LABEL[severity]}</span>
}
