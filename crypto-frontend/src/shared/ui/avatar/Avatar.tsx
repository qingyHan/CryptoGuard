import { cva, type VariantProps } from 'class-variance-authority'

import { cn } from '@/shared/lib/cn'

const avatarVariants = cva(
  'inline-flex shrink-0 items-center justify-center rounded-full border border-rule bg-ink-2 font-semibold text-text-1 select-none',
  {
    variants: {
      size: {
        sm: 'size-6 text-2xs',
        md: 'size-8 text-xs',
        lg: 'size-12 text-md',
      },
    },
    defaultVariants: { size: 'md' },
  },
)

export interface AvatarProps extends VariantProps<typeof avatarVariants> {
  /** The person's name; its first character is drawn. */
  name: string
  className?: string
}

/** A person's initial in a circle. Decorative: the name is always written next to it. */
export function Avatar({ name, size, className }: AvatarProps): React.JSX.Element {
  // The first code point, so a CJK character or a letter outside the BMP is drawn whole.
  const first = name.trim().codePointAt(0)
  const initial = first === undefined ? '' : String.fromCodePoint(first).toUpperCase()
  return (
    <span aria-hidden="true" className={cn(avatarVariants({ size }), className)}>
      {initial}
    </span>
  )
}
