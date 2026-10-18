import { cva } from 'class-variance-authority'

import { directionOf, formatSigned } from '@/shared/lib/format'

const deltaVariants = cva('whitespace-nowrap tabular', {
  variants: {
    direction: { up: 'text-up-fg', down: 'text-down-fg', flat: 'text-text-2' },
  },
})

const ARROW = { up: '▲', down: '▼', flat: '' } as const

export interface DeltaProps {
  /** The change, e.g. 0.82 for +0.82%. */
  value: number
  digits?: number
  unit?: string
}

/**
 * A rise or fall: always an arrow and a sign besides the colour, because the up/down pair is not
 * separable for everyone (04 §2.3); the colours follow the user's convention (data-direction).
 */
export function Delta({ value, digits = 2, unit = '%' }: DeltaProps): React.JSX.Element {
  const direction = directionOf(value, digits)
  return (
    <span className={deltaVariants({ direction })}>
      {direction !== 'flat' && <span aria-hidden="true">{ARROW[direction]} </span>}
      {formatSigned(value, digits)}
      {unit}
    </span>
  )
}
