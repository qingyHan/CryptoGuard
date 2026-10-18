import { cva, type VariantProps } from 'class-variance-authority'

import { formatNumber } from '@/shared/lib/format'

const numVariants = cva('font-semibold whitespace-nowrap text-text-1 tabular', {
  variants: {
    size: {
      /** In running text and in cells of a Table. */
      inline: 'font-medium',
      /** A statistic in a stat strip or a panel. */
      stat: 'text-xl leading-tight',
      /** The one main reading of a panel, such as a fused price. */
      readout: 'text-readout tracking-tight',
    },
  },
  defaultVariants: { size: 'inline' },
})

export interface NumProps extends VariantProps<typeof numVariants> {
  value: number
  digits?: number
  /** Set apart from the number, smaller and quieter (04 §3). */
  unit?: string
}

/** A reading: the number in tabular figures with its unit beside it. */
export function Num({ value, digits = 2, unit, size }: NumProps): React.JSX.Element {
  return (
    <span className={numVariants({ size })}>
      {formatNumber(value, digits)}
      {unit !== undefined && <span className="ml-1.5 text-sm font-normal tracking-normal text-text-3">{unit}</span>}
    </span>
  )
}
