import { cva, type VariantProps } from 'class-variance-authority'
import { useId } from 'react'

const markVariants = cva('shrink-0', {
  variants: { size: { xs: 'size-5', sm: 'size-6', md: 'size-8', lg: 'size-10', xl: 'size-16' } },
  defaultVariants: { size: 'md' },
})

/** The block's edge: a hexagon with rounded corners, in a 64-unit box. */
const HEX =
  'M27.5 6.1Q32 3.5 36.5 6.1L52.18 15.15Q56.68 17.75 56.68 22.95L56.68 41.05Q56.68 46.25 52.18 48.85L36.5 57.9Q32 60.5 27.5 57.9L11.82 48.85Q7.32 46.25 7.32 41.05L7.32 22.95Q7.32 17.75 11.82 15.15Z'

/** Six sources, one per corner, running in towards the calibrated reading; [x1, y1, x2, y2]. */
const SPOKES: readonly (readonly [number, number, number, number])[] = [
  [32, 9.48, 32, 19.46],
  [51.5, 20.74, 42.86, 25.73],
  [51.5, 43.26, 42.86, 38.27],
  [32, 54.52, 32, 44.54],
  [12.5, 43.26, 21.14, 38.27],
  [12.5, 20.74, 21.14, 25.73],
]
/** The source that was isolated: it is drawn faint and does not reach the circle. */
const ISOLATED = 2

/**
 * The product mark: a block (an isometric hexagon lit on three faces) whose six sources converge on one
 * calibrated reading — the tolerance circle and the fused-price diamond used across the product. One
 * source is faint: the one that was isolated. At `xs` the spokes and circle give way to the diamond alone.
 * Decorative; the name is written beside it.
 */
export function BrandMark({ size }: VariantProps<typeof markVariants>): React.JSX.Element {
  const clip = useId()
  const small = size === 'xs'
  return (
    <svg viewBox="0 0 64 64" fill="none" aria-hidden="true" className={markVariants({ size })}>
      <defs>
        <clipPath id={clip}>
          <path d={HEX} />
        </clipPath>
      </defs>
      <g clipPath={`url(#${clip})`}>
        <path d="M7.32 17.75L32 3.5L56.68 17.75L32 32Z" className="fill-brand" />
        <path d="M7.32 17.75L7.32 46.25L32 60.5L32 32Z" className="fill-accent" />
        <path d="M56.68 17.75L56.68 46.25L32 60.5L32 32Z" className="fill-consensus" />
        <path d="M7.32 17.75L32 3.5L56.68 17.75L32 32Z" className="fill-on-accent" fillOpacity="0.18" />
      </g>
      {!small && (
        <g className="stroke-on-accent" strokeWidth="2.8" strokeLinecap="round">
          {SPOKES.map(([x1, y1, x2, y2], index) => (
            <line
              key={x1 * 100 + y1}
              x1={x1}
              y1={y1}
              x2={x2}
              y2={y2}
              strokeOpacity={index === ISOLATED ? 0.32 : 0.95}
            />
          ))}
          <circle cx="32" cy="32" r="7.6" strokeWidth="2" />
        </g>
      )}
      <path d={small ? 'M32 24l8 8-8 8-8-8z' : 'M32 27.6l4.4 4.4-4.4 4.4-4.4-4.4z'} className="fill-on-accent" />
    </svg>
  )
}
