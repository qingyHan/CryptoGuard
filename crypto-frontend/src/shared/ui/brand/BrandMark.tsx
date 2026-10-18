import { cva, type VariantProps } from 'class-variance-authority'

const markVariants = cva('shrink-0 text-brand', {
  variants: { size: { sm: 'size-6', md: 'size-7', lg: 'size-9' } },
  defaultVariants: { size: 'md' },
})

/** The product mark: a reading centred inside its tolerance band. Decorative; the name is written beside it. */
export function BrandMark({ size }: VariantProps<typeof markVariants>): React.JSX.Element {
  return (
    <svg viewBox="0 0 28 28" fill="none" aria-hidden="true" className={markVariants({ size })}>
      <rect x="0.5" y="0.5" width="27" height="27" rx="7" className="fill-ink-2 stroke-rule" />
      <path d="M7 14h3M18 14h3" className="stroke-text-3" strokeWidth="1.4" strokeLinecap="round" />
      <circle cx="14" cy="14" r="7.5" stroke="currentColor" strokeWidth="1.6" />
      <circle cx="14" cy="14" r="2.4" fill="currentColor" />
    </svg>
  )
}
